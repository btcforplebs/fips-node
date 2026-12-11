//! `.fips` names inside the packet tunnel.
//!
//! The tunnel tells iOS that names under `fips` are answered by
//! [`RESOLVER`], an address inside `fd00::/8` (`NEDNSSettings`, match domain
//! `fips`). That address is routed into the tunnel, so a `.fips` lookup from
//! Safari or any other app arrives as an IPv6/UDP packet in
//! [`crate::FipsNode::send_packet`]. It is lifted out there and never enters
//! the mesh.
//!
//! The answer comes from the engine's own `.fips` responder, the way upstream
//! means an app-owned TUN to do it (`Node::dns_local_addr`): the DNS payload
//! goes to the responder's loopback socket and the answer is wrapped in a
//! reply packet for the phone. Going through the responder, and not working
//! the address out here, is what teaches the node the name's public key: an
//! `fd…` address is a hash, and without the key the first packet to it gets
//! "no route".
//!
//! What the responder answers: `<npub>.fips` gets its AAAA; any other name,
//! under `fips` or not, gets NXDOMAIN.
//!
//! Nothing here can reach real DNS. A query is only ever sent to the
//! responder on loopback ([`dial_addr`] refuses anything else), and when
//! there is no responder, or it does not answer, the phone gets SERVFAIL.
//!
//! ## DNS override servers
//!
//! With a DNS override the tunnel gives iOS one or more servers on the mesh
//! ([`dns_override_server`]) as its only resolvers. Their queries still go
//! into the mesh as the phone wrote them, to the server's mesh address; the
//! tunnel watches them on the way ([`Forwarder`]):
//!
//! - **Cache.** An answer the server gave is kept ([`CACHE_ENTRIES`]). Asked
//!   again within its TTL, the phone answers itself. Past its TTL a real
//!   answer is still handed over at once, with a 30 s TTL, for up to
//!   [`STALE_FOR`], and the query goes on to the server to refresh it; that
//!   reply only updates the cache.
//! - **Deadline.** A query the server has not answered in [`ANSWER_DEADLINE`]
//!   gets SERVFAIL, from the server's address, so iOS stops waiting (its own
//!   wait is 30 s). A reply that comes later is cached for the next ask.
//! - **Hold.** A fast negative answer (SERVFAIL, NXDOMAIN, REFUSED, an empty
//!   NOERROR) from one server is held while another server is still being
//!   asked the same question; a real answer from that one is handed over in
//!   its place. Without a second server in flight it goes straight through.
//!   (nostr-vpn's fast-negative hold, for queries iOS spreads over servers.)
//!
//! None of this opens a socket or asks anything outside the mesh: a query is
//! either answered here or carried to the server it was written to, and a
//! failure is SERVFAIL. A server's failure never replaces a cached answer.

use std::collections::HashMap;
use std::net::{Ipv6Addr, SocketAddr, UdpSocket};
use std::sync::mpsc::{Receiver, RecvTimeoutError, SyncSender, TrySendError, sync_channel};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use crate::PacketSink;

/// The in-tunnel resolver: the address the tunnel gives iOS as the DNS
/// server for `fips`. It is inside `fd00::/8` so the tunnel's one route
/// carries it, and it is not a node: a mesh address is `fd` plus 15 hash
/// bytes, and no key is known to hash to this.
pub const RESOLVER: Ipv6Addr = Ipv6Addr::new(0xfd00, 0, 0, 0, 0, 0, 0, 0x53);

const DNS_PORT: u16 = 53;
const IPV6_HEADER: usize = 40;
const UDP_HEADER: usize = 8;
const NEXT_HEADER_UDP: u8 = 17;
const DNS_HEADER: usize = 12;

/// How long one query waits for the responder. It is in this process and
/// answers in well under a millisecond; this only bounds a dead one.
const ANSWER_WAIT: Duration = Duration::from_millis(500);
/// Queries waiting for the worker. More than this and the newest is dropped;
/// the phone's resolver asks again.
const QUEUE: usize = 64;
/// The largest answer read from the responder (it sends at most 512 bytes
/// without EDNS; the room is for one that does).
const MAX_ANSWER: usize = 1232;

/// How long a query to a DNS override server waits for the server before the
/// phone gets SERVFAIL.
pub const ANSWER_DEADLINE: Duration = Duration::from_millis(1500);
/// How long past its TTL a real answer is still handed over while it is
/// refreshed (RFC 8767 suggests one to three days).
pub const STALE_FOR: Duration = Duration::from_secs(24 * 3600);
/// The TTL a stale answer goes out with (RFC 8767 §4).
const STALE_TTL: u32 = 30;
/// Answers kept; the oldest goes when it is full.
pub const CACHE_ENTRIES: usize = 512;
/// Queries watched at once; past this one goes to the server unwatched.
const PENDING_MAX: usize = 256;
/// How long a query stays watched after it was answered here, so its
/// server's late reply still lands in the cache and not at the phone.
const LATE_FOR: Duration = Duration::from_secs(10);
/// The longest TTL kept, and the largest answer.
const MAX_TTL: u32 = 24 * 3600;
const MAX_CACHED: usize = 4096;
/// The worker's longest sleep, so a missed wake costs at most this.
const TICK: Duration = Duration::from_millis(250);

/// A DNS query the phone sent to [`RESOLVER`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Query {
    /// Who asked: where the answer goes.
    pub from: Ipv6Addr,
    pub from_port: u16,
    /// The DNS message, without IP or UDP headers.
    pub payload: Vec<u8>,
}

/// The query in `packet`, if it is one for the in-tunnel resolver: IPv6, UDP
/// right after the fixed header, from the phone's own tunnel address `own`
/// to [`RESOLVER`] port 53. Anything else is `None` and is the node's to
/// carry or refuse.
pub fn query_of(packet: &[u8], own: Ipv6Addr) -> Option<Query> {
    udp53_query(packet, own).filter(|(to, _)| *to == RESOLVER).map(|(_, q)| q)
}

/// A DNS query the phone sent to a DNS override server: the server and the
/// query. `None` for anything else.
pub fn override_query_of(packet: &[u8], own: Ipv6Addr) -> Option<(Ipv6Addr, Query)> {
    udp53_query(packet, own).filter(|(to, _)| *to != RESOLVER && is_override_server(*to))
}

/// An IPv6/UDP datagram from `own` to some address port 53: where to, and
/// the query.
fn udp53_query(packet: &[u8], own: Ipv6Addr) -> Option<(Ipv6Addr, Query)> {
    if packet.len() < IPV6_HEADER + UDP_HEADER || packet[0] >> 4 != 6 || packet[6] != NEXT_HEADER_UDP {
        return None;
    }
    let addr = |at: usize| Ipv6Addr::from(<[u8; 16]>::try_from(&packet[at..at + 16]).unwrap());
    let word = |at: usize| u16::from_be_bytes([packet[at], packet[at + 1]]);
    let (from, to) = (addr(8), addr(24));
    if from != own || word(IPV6_HEADER + 2) != DNS_PORT {
        return None;
    }
    // The UDP length must fit both the IPv6 payload length and the bytes
    // that are really there.
    let udp_len = word(IPV6_HEADER + 4) as usize;
    if udp_len < UDP_HEADER || udp_len > word(4) as usize || IPV6_HEADER + udp_len > packet.len() {
        return None;
    }
    Some((
        to,
        Query { from, from_port: word(IPV6_HEADER), payload: packet[IPV6_HEADER + UDP_HEADER..IPV6_HEADER + udp_len].to_vec() },
    ))
}

/// A DNS reply in `packet` from a DNS override server: (server, to, to
/// port, message). Only checks the shape and the source; the [`Forwarder`]
/// decides whether it is one it is waiting for.
fn override_reply_of(packet: &[u8]) -> Option<(Ipv6Addr, Ipv6Addr, u16, &[u8])> {
    if packet.len() < IPV6_HEADER + UDP_HEADER + DNS_HEADER || packet[0] >> 4 != 6 || packet[6] != NEXT_HEADER_UDP {
        return None;
    }
    let word = |at: usize| u16::from_be_bytes([packet[at], packet[at + 1]]);
    if word(IPV6_HEADER) != DNS_PORT {
        return None;
    }
    let udp_len = word(IPV6_HEADER + 4) as usize;
    if udp_len < UDP_HEADER + DNS_HEADER || udp_len > word(4) as usize || IPV6_HEADER + udp_len > packet.len() {
        return None;
    }
    let addr = |at: usize| Ipv6Addr::from(<[u8; 16]>::try_from(&packet[at..at + 16]).unwrap());
    let server = addr(8);
    if server == RESOLVER || !is_override_server(server) {
        return None;
    }
    Some((server, addr(24), word(IPV6_HEADER + 2), &packet[IPV6_HEADER + UDP_HEADER..IPV6_HEADER + udp_len]))
}

/// The IPv6/UDP packet that carries the DNS message `payload` from
/// [`RESOLVER`] port 53 back to `to`.
pub fn reply_packet(to: Ipv6Addr, to_port: u16, payload: &[u8]) -> Vec<u8> {
    reply_from(RESOLVER, to, to_port, payload)
}

/// The IPv6/UDP packet that carries `payload` from `from` port 53 to `to`.
pub fn reply_from(from: Ipv6Addr, to: Ipv6Addr, to_port: u16, payload: &[u8]) -> Vec<u8> {
    let udp_len = UDP_HEADER + payload.len();
    let mut p = vec![0u8; IPV6_HEADER + udp_len];
    p[0] = 0x60;
    p[4..6].copy_from_slice(&(udp_len as u16).to_be_bytes());
    p[6] = NEXT_HEADER_UDP;
    p[7] = 64;
    p[8..24].copy_from_slice(&from.octets());
    p[24..40].copy_from_slice(&to.octets());
    p[40..42].copy_from_slice(&DNS_PORT.to_be_bytes());
    p[42..44].copy_from_slice(&to_port.to_be_bytes());
    p[44..46].copy_from_slice(&(udp_len as u16).to_be_bytes());
    p[48..].copy_from_slice(payload);
    let sum = udp_checksum(&p);
    p[46..48].copy_from_slice(&sum.to_be_bytes());
    p
}

/// The UDP checksum of an IPv6/UDP packet (RFC 8200 §8.1), computed with
/// the packet's own checksum field read as it stands: zero there gives the
/// value to write, and a packet with a good checksum gives 0xffff.
fn udp_checksum(packet: &[u8]) -> u16 {
    let udp = &packet[IPV6_HEADER..];
    let mut sum: u32 = 0;
    let mut add = |bytes: &[u8]| {
        for pair in bytes.chunks(2) {
            sum += u32::from(u16::from_be_bytes([pair[0], *pair.get(1).unwrap_or(&0)]));
        }
    };
    add(&packet[8..40]);
    add(&(udp.len() as u32).to_be_bytes());
    add(&[0, 0, 0, NEXT_HEADER_UDP]);
    add(udp);
    while sum >> 16 != 0 {
        sum = (sum & 0xffff) + (sum >> 16);
    }
    // A computed zero goes out as 0xffff: zero means "no checksum", which
    // IPv6 does not allow.
    match !(sum as u16) {
        0 => 0xffff,
        s => s,
    }
}

/// SERVFAIL for `query`: its id, the response bit, its RD bit, and no
/// records or question. `None` when `query` is not a DNS query at all (too
/// short, or itself a response), which gets no answer.
pub fn servfail(query: &[u8]) -> Option<Vec<u8>> {
    if query.len() < DNS_HEADER || query[2] & 0x80 != 0 {
        return None;
    }
    let mut r = vec![0u8; DNS_HEADER];
    r[..2].copy_from_slice(&query[..2]);
    r[2] = 0x80 | (query[2] & 0x01);
    r[3] = 2;
    Some(r)
}

/// Where to reach the engine's responder from this process, or `None` when
/// it is not on loopback: a query is never sent off the phone. A responder
/// bound to the wildcard address is dialled on loopback.
pub fn dial_addr(responder: SocketAddr) -> Option<SocketAddr> {
    let ip = responder.ip();
    if ip.is_loopback() {
        Some(responder)
    } else if ip.is_unspecified() {
        Some(SocketAddr::new(Ipv6Addr::LOCALHOST.into(), responder.port()))
    } else {
        None
    }
}

/// The node's packet callback, shared by the pump and the resolver so the
/// app still gets one packet at a time.
pub(crate) type SharedSink = Arc<Mutex<PacketSink>>;

/// A packet from the mesh for the phone. A DNS override server's reply goes
/// through the [`Forwarder`] of the node whose callback `sink` is first: it
/// may be cached and kept, or stand in for a held one.
pub(crate) fn deliver(sink: &SharedSink, packet: &[u8]) {
    if let Some((server, to, port, msg)) = override_reply_of(packet)
        && let Some(fwd) = forwarder_of(sink)
    {
        let out = lock(&fwd).on_reply(server, to, port, msg, Instant::now());
        for p in out.unwrap_or_else(|| vec![packet.to_vec()]) {
            push(sink, &p);
        }
        return;
    }
    push(sink, packet);
}

fn push(sink: &SharedSink, packet: &[u8]) {
    (sink.lock().unwrap_or_else(|e| e.into_inner()))(packet);
}

fn lock<T>(m: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

/// The DNS override servers' mesh addresses, as [`dns_override_server`]
/// worked them out. Process-wide: the app asks for them before the node
/// starts, and there is one node.
static OVERRIDE_SERVERS: Mutex<Vec<Ipv6Addr>> = Mutex::new(Vec::new());

fn note_override_server(addr: Ipv6Addr) {
    let mut servers = lock(&OVERRIDE_SERVERS);
    if !servers.contains(&addr) {
        servers.push(addr);
    }
}

fn is_override_server(addr: Ipv6Addr) -> bool {
    lock(&OVERRIDE_SERVERS).contains(&addr)
}

/// Each running resolver's [`Forwarder`], by its packet callback, so the
/// pump's [`deliver`] finds the one its node's queries went through.
type Forwarders = Vec<(usize, Arc<Mutex<Forwarder>>)>;
static FORWARDERS: Mutex<Forwarders> = Mutex::new(Vec::new());

fn sink_key(sink: &SharedSink) -> usize {
    Arc::as_ptr(sink) as *const () as usize
}

fn forwarder_of(sink: &SharedSink) -> Option<Arc<Mutex<Forwarder>>> {
    let key = sink_key(sink);
    lock(&FORWARDERS).iter().find(|(k, _)| *k == key).map(|(_, f)| f.clone())
}

enum Job {
    /// A `.fips` query for the responder.
    Fips(Query),
    /// A packet answered here, for the phone.
    Deliver(Vec<u8>),
    /// A query started being watched: look at the deadlines again.
    Wake,
}

/// The in-tunnel resolver: a worker that asks the engine's responder and
/// hands the answer to the phone, and the [`Forwarder`] that watches queries
/// to DNS override servers. Dropping it stops the worker and waits for it,
/// so no packet callback runs afterwards from here.
pub(crate) struct Resolver {
    own: Ipv6Addr,
    sink_key: usize,
    fwd: Arc<Mutex<Forwarder>>,
    jobs: Option<SyncSender<Job>>,
    worker: Option<std::thread::JoinHandle<()>>,
}

impl Resolver {
    /// `responder` is the engine's `.fips` responder (`Node::dns_local_addr`),
    /// `None` when it is off (`dns.enabled: false`) or did not come up. The
    /// resolver runs either way: without a responder every query gets
    /// SERVFAIL, so a `.fips` name fails at once and is asked nowhere else.
    pub(crate) fn start(own: Ipv6Addr, responder: Option<SocketAddr>, sink: SharedSink) -> std::io::Result<Self> {
        let upstream = match responder.and_then(dial_addr) {
            Some(addr) => {
                let bind: SocketAddr = if addr.is_ipv6() { "[::1]:0" } else { "127.0.0.1:0" }.parse().unwrap();
                let sock = UdpSocket::bind(bind)?;
                sock.connect(addr)?;
                sock.set_read_timeout(Some(ANSWER_WAIT))?;
                Some(sock)
            }
            None => {
                if let Some(addr) = responder {
                    tracing::warn!(%addr, ".fips responder is not on loopback; names will not resolve");
                }
                None
            }
        };
        let fwd = Arc::new(Mutex::new(Forwarder::default()));
        let sink_key = sink_key(&sink);
        let (jobs, queue) = sync_channel(QUEUE);
        let worker = {
            let fwd = fwd.clone();
            std::thread::Builder::new().name("fipsnode-dns".into()).spawn(move || work(queue, upstream, sink, fwd))?
        };
        lock(&FORWARDERS).push((sink_key, fwd.clone()));
        Ok(Self { own, sink_key, fwd, jobs: Some(jobs), worker: Some(worker) })
    }

    /// Whether names resolve: the engine's responder is up and reachable.
    pub(crate) fn serving(responder: Option<SocketAddr>) -> bool {
        responder.and_then(dial_addr).is_some()
    }

    /// Take `packet` if it is a query for the resolver, or one to a DNS
    /// override server answered here. `true` means it was taken (answered
    /// later on the packet callback, or dropped because the queue is full)
    /// and must not go into the mesh. A query to a DNS override server that
    /// is not answered here is left to go on, unchanged, to that server.
    pub(crate) fn take(&self, packet: &[u8]) -> bool {
        if let Some(query) = query_of(packet, self.own) {
            if let Some(jobs) = &self.jobs
                && let Err(TrySendError::Full(_)) = jobs.try_send(Job::Fips(query))
            {
                tracing::debug!(".fips query dropped: the resolver is busy");
            }
            return true;
        }
        let Some((server, query)) = override_query_of(packet, self.own) else {
            return false;
        };
        let step = lock(&self.fwd).on_query(server, &query, Instant::now());
        if let Some(jobs) = &self.jobs {
            if let Some(answer) = step.answer {
                // A full queue drops the answer: the phone asks again.
                let _ = jobs.try_send(Job::Deliver(answer));
            } else if step.watched {
                let _ = jobs.try_send(Job::Wake);
            }
        }
        !step.to_server
    }
}

impl Drop for Resolver {
    fn drop(&mut self) {
        lock(&FORWARDERS).retain(|(k, f)| !(*k == self.sink_key && Arc::ptr_eq(f, &self.fwd)));
        self.jobs.take();
        if let Some(worker) = self.worker.take() {
            let _ = worker.join();
        }
    }
}

fn work(queue: Receiver<Job>, upstream: Option<UdpSocket>, sink: SharedSink, fwd: Arc<Mutex<Forwarder>>) {
    loop {
        let wait = lock(&fwd).next_deadline().map_or(TICK, |d| d.saturating_duration_since(Instant::now()).min(TICK));
        match queue.recv_timeout(wait) {
            Ok(Job::Fips(query)) => {
                let answer = upstream.as_ref().and_then(|sock| ask(sock, &query.payload)).or_else(|| servfail(&query.payload));
                if let Some(answer) = answer {
                    push(&sink, &reply_packet(query.from, query.from_port, &answer));
                }
            }
            Ok(Job::Deliver(packet)) => push(&sink, &packet),
            Ok(Job::Wake) | Err(RecvTimeoutError::Timeout) => {}
            Err(RecvTimeoutError::Disconnected) => break,
        }
        let out = lock(&fwd).sweep(Instant::now());
        for packet in out {
            push(&sink, &packet);
        }
    }
}

// ---- DNS override: cache, deadline, hold ---------------------------------

/// What to do with one query to a DNS override server.
#[derive(Debug, Default, PartialEq, Eq)]
pub struct Step {
    /// An answer for the phone, made here.
    pub answer: Option<Vec<u8>>,
    /// Whether the query goes on into the mesh to its server.
    pub to_server: bool,
    /// Whether a deadline was set for it.
    pub watched: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Mode {
    /// The phone waits for this one.
    Answer,
    /// The phone has a stale answer; the reply only refreshes the cache.
    Refresh,
    /// Answered here already; a reply only goes into the cache.
    Late,
}

struct Pending {
    key: Vec<u8>,
    phone: Ipv6Addr,
    query: Vec<u8>,
    deadline: Instant,
    mode: Mode,
    /// A fast negative from this query's server, waiting on another server.
    held: Option<Vec<u8>>,
}

struct Entry {
    msg: Vec<u8>,
    at: Instant,
    ttl: u32,
    positive: bool,
}

/// Queries to DNS override servers on their way, and the answers kept. See
/// the module docs. Pure: time comes in as `now`, packets go out as values.
#[derive(Default)]
pub struct Forwarder {
    cache: HashMap<Vec<u8>, Entry>,
    /// By (server, phone port, DNS id).
    pending: HashMap<(Ipv6Addr, u16, u16), Pending>,
}

impl Forwarder {
    /// The phone sent `query` to `server`.
    pub fn on_query(&mut self, server: Ipv6Addr, query: &Query, now: Instant) -> Step {
        let q = &query.payload;
        let Some(key) = question_key(q).filter(|_| q[2] & 0x80 == 0) else {
            return Step { to_server: true, ..Step::default() };
        };
        let id = u16::from_be_bytes([q[0], q[1]]);
        let slot = (server, query.from_port, id);
        if let Some(e) = self.cache.get(&key) {
            let age = now.saturating_duration_since(e.at);
            if age < Duration::from_secs(e.ttl.into()) {
                let msg = answer_from(&e.msg, q, |ttl| ttl.saturating_sub(age.as_secs() as u32));
                return Step { answer: msg.map(|m| reply_from(server, query.from, query.from_port, &m)), ..Step::default() };
            }
            if e.positive && age < Duration::from_secs(e.ttl.into()) + STALE_FOR {
                let msg = answer_from(&e.msg, q, |_| STALE_TTL).map(|m| reply_from(server, query.from, query.from_port, &m));
                // One refresh at a time per question.
                let refreshing = self.pending.values().any(|p| p.key == key && p.mode != Mode::Late);
                let watch = !refreshing && self.pending.len() < PENDING_MAX && !self.pending.contains_key(&slot);
                if watch {
                    self.watch(slot, key, query, now + LATE_FOR, Mode::Refresh);
                }
                return Step { answer: msg, to_server: watch, watched: false };
            }
            self.cache.remove(&key);
        }
        if self.pending.contains_key(&slot) {
            // iOS sent the same query again: it is already watched.
            return Step { to_server: true, ..Step::default() };
        }
        if self.pending.len() >= PENDING_MAX {
            return Step { to_server: true, ..Step::default() };
        }
        self.watch(slot, key, query, now + ANSWER_DEADLINE, Mode::Answer);
        Step { to_server: true, watched: true, answer: None }
    }

    fn watch(&mut self, slot: (Ipv6Addr, u16, u16), key: Vec<u8>, query: &Query, deadline: Instant, mode: Mode) {
        self.pending.insert(slot, Pending { key, phone: query.from, query: query.payload.clone(), deadline, mode, held: None });
    }

    /// `server` replied `msg` to the phone's address `to`, port `port`.
    /// `None` when it is no reply this is waiting for: hand it on as it is.
    /// Otherwise the packets for the phone, often none.
    pub fn on_reply(&mut self, server: Ipv6Addr, to: Ipv6Addr, port: u16, msg: &[u8], now: Instant) -> Option<Vec<Vec<u8>>> {
        if msg.len() < DNS_HEADER || msg[2] & 0x80 == 0 {
            return None;
        }
        let slot = (server, port, u16::from_be_bytes([msg[0], msg[1]]));
        let p = self.pending.get(&slot).filter(|p| p.phone == to)?;
        if question_key(msg).as_ref() != Some(&p.key) {
            // Not an answer to the question asked: drop it, keep waiting.
            return Some(Vec::new());
        }
        let p = self.pending.remove(&slot).unwrap();
        self.store(&p.key, msg, now);
        let mut out = Vec::new();
        match p.mode {
            Mode::Refresh | Mode::Late => {}
            Mode::Answer if fast_negative(msg) => {
                let other_asked =
                    self.pending.iter().any(|(s, o)| s.0 != server && o.key == p.key && o.mode == Mode::Answer && o.held.is_none());
                if other_asked {
                    self.pending.insert(slot, Pending { held: Some(msg.to_vec()), ..p });
                } else {
                    // Nobody left who could do better: every held negative goes too.
                    out.push(reply_from(server, to, port, msg));
                    self.release_held(&p.key, None, now, &mut out);
                }
            }
            Mode::Answer => {
                out.push(reply_from(server, to, port, msg));
                self.release_held(&p.key, Some(msg), now, &mut out);
            }
        }
        Some(out)
    }

    /// Hand over every negative held for `key`: `real` in its place when
    /// there is one, else the negative itself.
    fn release_held(&mut self, key: &[u8], real: Option<&[u8]>, now: Instant, out: &mut Vec<Vec<u8>>) {
        for ((server, port, id), p) in self.pending.iter_mut() {
            if p.key != key || p.mode != Mode::Answer {
                continue;
            }
            let Some(held) = p.held.take() else { continue };
            let mut msg = real.map_or(held, |r| r.to_vec());
            msg[..2].copy_from_slice(&id.to_be_bytes());
            out.push(reply_from(*server, p.phone, *port, &msg));
            p.mode = Mode::Late;
            p.deadline = now + LATE_FOR;
        }
    }

    /// Queries past their deadline: SERVFAIL (or a held negative) for the
    /// ones the phone waits on, and forget the rest.
    pub fn sweep(&mut self, now: Instant) -> Vec<Vec<u8>> {
        let mut out = Vec::new();
        let due: Vec<_> = self.pending.iter().filter(|(_, p)| p.deadline <= now).map(|(s, _)| *s).collect();
        let mut keys = Vec::new();
        for slot in due {
            let p = self.pending.get_mut(&slot).unwrap();
            if p.mode != Mode::Answer {
                self.pending.remove(&slot);
                continue;
            }
            let (server, port, _) = slot;
            if let Some(msg) = p.held.take().or_else(|| servfail(&p.query)) {
                out.push(reply_from(server, p.phone, port, &msg));
            }
            p.mode = Mode::Late;
            p.deadline = now + LATE_FOR;
            keys.push(p.key.clone());
        }
        // A server that went silent ends the hold for the others.
        for key in keys {
            let waiting = self.pending.values().any(|o| o.key == key && o.mode == Mode::Answer && o.held.is_none());
            if !waiting {
                self.release_held(&key, None, now, &mut out);
            }
        }
        out
    }

    /// The soonest deadline, for the worker's sleep.
    pub fn next_deadline(&self) -> Option<Instant> {
        self.pending.values().map(|p| p.deadline).min()
    }

    /// Keep `msg` for `key` if it is an answer worth keeping. A failure
    /// never replaces what is kept.
    fn store(&mut self, key: &[u8], msg: &[u8], now: Instant) {
        let Some((ttl, positive)) = cacheable(msg) else { return };
        if !positive && ttl == 0 {
            return;
        }
        if self.cache.len() >= CACHE_ENTRIES
            && !self.cache.contains_key(key)
            && let Some(oldest) = self.cache.iter().min_by_key(|(_, e)| e.at).map(|(k, _)| k.clone())
        {
            self.cache.remove(&oldest);
        }
        self.cache.insert(key.to_vec(), Entry { msg: msg.to_vec(), at: now, ttl, positive });
    }

    /// How many answers are kept.
    pub fn cached(&self) -> usize {
        self.cache.len()
    }
}

/// The cache key of a message's question: its name in lower case, type,
/// class, and the CD bit. `None` unless there is exactly one question with
/// an uncompressed name.
fn question_key(msg: &[u8]) -> Option<Vec<u8>> {
    if msg.len() < DNS_HEADER || u16::from_be_bytes([msg[4], msg[5]]) != 1 {
        return None;
    }
    let end = skip_name(msg, DNS_HEADER, false)? + 4;
    if end > msg.len() {
        return None;
    }
    let mut key: Vec<u8> = msg[DNS_HEADER..end].iter().map(u8::to_ascii_lowercase).collect();
    key.push(msg[3] & 0x10);
    Some(key)
}

/// The offset after the name at `at`. Compression pointers are followed
/// only when `pointers` (answers use them, questions from a stub do not).
fn skip_name(msg: &[u8], mut at: usize, pointers: bool) -> Option<usize> {
    loop {
        let len = *msg.get(at)? as usize;
        match len {
            0 => return Some(at + 1),
            l if l & 0xc0 == 0xc0 => return pointers.then_some(at + 2).filter(|e| *e <= msg.len()),
            l if l & 0xc0 != 0 => return None,
            l => at += 1 + l,
        }
    }
}

/// One resource record: (offset of its TTL, type, offset of its data, data
/// length, section: 0 answer, 1 authority, 2 additional).
type Record = (usize, u16, usize, usize, u8);

/// Every resource record after the question. `None` if the message does
/// not parse.
fn records(msg: &[u8]) -> Option<Vec<Record>> {
    let count = |at: usize| u16::from_be_bytes([msg[at], msg[at + 1]]) as usize;
    if msg.len() < DNS_HEADER || count(4) != 1 {
        return None;
    }
    let mut at = skip_name(msg, DNS_HEADER, true)? + 4;
    let mut out = Vec::new();
    for (section, n) in [count(6), count(8), count(10)].into_iter().enumerate() {
        for _ in 0..n {
            at = skip_name(msg, at, true)?;
            if at + 10 > msg.len() {
                return None;
            }
            let rtype = u16::from_be_bytes([msg[at], msg[at + 1]]);
            let rdlen = u16::from_be_bytes([msg[at + 8], msg[at + 9]]) as usize;
            let data = at + 10;
            if data + rdlen > msg.len() {
                return None;
            }
            out.push((at + 4, rtype, data, rdlen, section as u8));
            at = data + rdlen;
        }
    }
    Some(out)
}

const TYPE_SOA: u16 = 6;
const TYPE_OPT: u16 = 41;

fn ttl_at(msg: &[u8], at: usize) -> u32 {
    u32::from_be_bytes(msg[at..at + 4].try_into().unwrap())
}

/// How long `msg` may be kept and whether it is a real answer. Kept: an
/// untruncated NOERROR with answers (TTL = the smallest), or NXDOMAIN / an
/// empty NOERROR with an SOA saying how long (RFC 2308). Nothing else.
fn cacheable(msg: &[u8]) -> Option<(u32, bool)> {
    if msg.len() < DNS_HEADER || msg[2] & 0x80 == 0 || msg[2] & 0x02 != 0 || msg.len() > MAX_CACHED {
        return None;
    }
    let rcode = msg[3] & 0x0f;
    let rrs = records(msg)?;
    let answers: Vec<_> = rrs.iter().filter(|r| r.4 == 0).collect();
    match rcode {
        0 if !answers.is_empty() => Some((answers.iter().map(|r| ttl_at(msg, r.0)).min()?.min(MAX_TTL), true)),
        0 | 3 => {
            let soa = rrs.iter().find(|r| r.4 == 1 && r.1 == TYPE_SOA && r.3 >= 4)?;
            let minimum = ttl_at(msg, soa.2 + soa.3 - 4);
            Some((ttl_at(msg, soa.0).min(minimum).min(MAX_TTL), false))
        }
        _ => None,
    }
}

/// SERVFAIL, NXDOMAIN, REFUSED, or NOERROR with no answer: something a
/// better server might beat.
fn fast_negative(msg: &[u8]) -> bool {
    let rcode = msg[3] & 0x0f;
    matches!(rcode, 2 | 3 | 5) || (rcode == 0 && u16::from_be_bytes([msg[6], msg[7]]) == 0)
}

/// A kept answer for `query`: its id and RD bit, every TTL through `ttl`
/// (OPT's TTL field is flags and is left alone).
fn answer_from(kept: &[u8], query: &[u8], ttl: impl Fn(u32) -> u32) -> Option<Vec<u8>> {
    let mut msg = kept.to_vec();
    msg[..2].copy_from_slice(&query[..2]);
    msg[2] = (msg[2] & !0x01) | (query[2] & 0x01);
    for (at, rtype, ..) in records(&msg)? {
        if rtype != TYPE_OPT {
            let t = ttl(ttl_at(&msg, at));
            msg[at..at + 4].copy_from_slice(&t.to_be_bytes());
        }
    }
    Some(msg)
}

/// One question to the responder: its answer, matched by DNS id so a late
/// answer to an earlier query is not handed to this one.
fn ask(sock: &UdpSocket, payload: &[u8]) -> Option<Vec<u8>> {
    if payload.len() < 2 || sock.send(payload).is_err() {
        return None;
    }
    let end = Instant::now() + ANSWER_WAIT;
    let mut buf = [0u8; MAX_ANSWER];
    while Instant::now() < end {
        match sock.recv(&mut buf) {
            Ok(n) if n >= DNS_HEADER && buf[..2] == payload[..2] => return Some(buf[..n].to_vec()),
            Ok(_) => {}
            Err(_) => return None,
        }
    }
    None
}

/// A DNS server, by npub: a resolver on the mesh the tunnel hands iOS as its
/// only DNS server when the user picks one (`TunnelNetworkSettings`). Its
/// mesh address, after asking the responder for `<npub>.fips` so the node
/// holds the server's key before the first query reaches for it: an `fd…`
/// address alone is a hash, and a server two hops away would get "no route".
/// `None` if `npub` is not one; the warm-up is best effort.
pub fn dns_override_server(npub: &str, responder: Option<SocketAddr>) -> Option<Ipv6Addr> {
    let npub = npub.trim();
    let address = fips::fips_core::identity::PeerIdentity::from_npub(npub).ok()?.address().to_ipv6();
    note_override_server(address);
    let sock = responder.and_then(dial_addr).and_then(|addr| {
        let bind: SocketAddr = if addr.is_ipv6() { "[::1]:0" } else { "127.0.0.1:0" }.parse().ok()?;
        let sock = UdpSocket::bind(bind).ok()?;
        sock.connect(addr).ok()?;
        sock.set_read_timeout(Some(ANSWER_WAIT)).ok()?;
        Some(sock)
    });
    if let Some(sock) = sock {
        let _ = ask(&sock, &aaaa_query(&format!("{npub}.fips")));
    }
    Some(address)
}

/// A one-question AAAA query for `name`, recursion desired.
fn aaaa_query(name: &str) -> Vec<u8> {
    let mut q = vec![0xf1, 0x95, 0x01, 0x00, 0, 1, 0, 0, 0, 0, 0, 0];
    for label in name.split('.').filter(|l| !l.is_empty()) {
        q.push(label.len().min(63) as u8);
        q.extend_from_slice(&label.as_bytes()[..label.len().min(63)]);
    }
    q.extend_from_slice(&[0, 0, 28, 0, 1]);
    q
}

#[cfg(test)]
mod tests {
    use super::*;

    const OWN: Ipv6Addr = Ipv6Addr::new(0xfd12, 0x3456, 0, 0, 0, 0, 0, 1);

    /// An IPv6/UDP packet with `payload`, as the phone's resolver sends it.
    fn udp(from: Ipv6Addr, to: Ipv6Addr, from_port: u16, to_port: u16, payload: &[u8]) -> Vec<u8> {
        let udp_len = 8 + payload.len();
        let mut p = vec![0u8; 40 + udp_len];
        p[0] = 0x60;
        p[4..6].copy_from_slice(&(udp_len as u16).to_be_bytes());
        p[6] = 17;
        p[7] = 64;
        p[8..24].copy_from_slice(&from.octets());
        p[24..40].copy_from_slice(&to.octets());
        p[40..42].copy_from_slice(&from_port.to_be_bytes());
        p[42..44].copy_from_slice(&to_port.to_be_bytes());
        p[44..46].copy_from_slice(&(udp_len as u16).to_be_bytes());
        p[48..].copy_from_slice(payload);
        p
    }

    const Q: &[u8] = &[0xab, 0xcd, 0x01, 0x00, 0, 1, 0, 0, 0, 0, 0, 0, 1, b'x', 4, b'f', b'i', b'p', b's', 0, 0, 28, 0, 1];

    #[test]
    fn the_resolver_address_is_routed_into_the_tunnel() {
        assert_eq!(RESOLVER.octets()[0], 0xfd, "outside fd00::/8 the tunnel's route does not carry it");
        assert_eq!(RESOLVER.to_string(), "fd00::53");
    }

    #[test]
    fn a_query_to_the_resolver_is_lifted_out() {
        let q = query_of(&udp(OWN, RESOLVER, 50123, 53, Q), OWN).expect("a query");
        assert_eq!(q, Query { from: OWN, from_port: 50123, payload: Q.to_vec() });
    }

    #[test]
    fn everything_else_is_left_to_the_node() {
        let other = Ipv6Addr::new(0xfd99, 0, 0, 0, 0, 0, 0, 7);
        assert!(query_of(&udp(OWN, other, 50123, 53, Q), OWN).is_none(), "DNS to a mesh node");
        assert!(query_of(&udp(OWN, RESOLVER, 50123, 5353, Q), OWN).is_none(), "another port");
        assert!(query_of(&udp(other, RESOLVER, 50123, 53, Q), OWN).is_none(), "not from the phone's own address");
        let mut tcp = udp(OWN, RESOLVER, 50123, 53, Q);
        tcp[6] = 6;
        assert!(query_of(&tcp, OWN).is_none(), "TCP");
        let mut v4 = udp(OWN, RESOLVER, 50123, 53, Q);
        v4[0] = 0x45;
        assert!(query_of(&v4, OWN).is_none(), "not IPv6");
        let whole = udp(OWN, RESOLVER, 50123, 53, Q);
        for cut in [0, 39, 47] {
            assert!(query_of(&whole[..cut], OWN).is_none(), "{cut} bytes");
        }
    }

    #[test]
    fn a_udp_length_that_lies_is_refused() {
        let good = udp(OWN, RESOLVER, 50123, 53, Q);
        let mut long = good.clone();
        long[44..46].copy_from_slice(&((8 + Q.len() + 1) as u16).to_be_bytes());
        assert!(query_of(&long, OWN).is_none(), "longer than the packet");
        let mut short = good.clone();
        short[44..46].copy_from_slice(&7u16.to_be_bytes());
        assert!(query_of(&short, OWN).is_none(), "shorter than a UDP header");
        // Trailing bytes after the UDP datagram are not part of the query.
        let mut padded = good.clone();
        padded.extend_from_slice(b"junk");
        assert_eq!(query_of(&padded, OWN).unwrap().payload, Q);
    }

    #[test]
    fn the_reply_goes_back_from_the_resolver_with_a_good_checksum() {
        let answer = b"\xab\xcd\x85\x00some answer";
        let p = reply_packet(OWN, 50123, answer);
        assert_eq!(p[0] >> 4, 6);
        assert_eq!(p[6], 17);
        assert_eq!(u16::from_be_bytes([p[4], p[5]]) as usize, 8 + answer.len());
        assert_eq!(p[8..24], RESOLVER.octets());
        assert_eq!(p[24..40], OWN.octets());
        assert_eq!(u16::from_be_bytes([p[40], p[41]]), 53);
        assert_eq!(u16::from_be_bytes([p[42], p[43]]), 50123);
        assert_eq!(&p[48..], answer);
        assert_ne!(&p[46..48], &[0, 0], "IPv6 UDP must carry a checksum");
        assert_eq!(udp_checksum(&p), 0xffff, "summing a packet with its checksum in place gives all ones");
        let mut bad = p.clone();
        bad[50] ^= 1;
        assert_ne!(udp_checksum(&bad), 0xffff, "or this check proves nothing");
        // An odd-length payload pads with a zero byte.
        assert_eq!(udp_checksum(&reply_packet(OWN, 1, b"odd")), 0xffff);
    }

    #[test]
    fn a_known_checksum() {
        // ::1 -> ::1, ports 1 -> 2, payload "hi": worked by hand.
        // pseudo: 1 + 1 + len 10 + nh 17 = 0x1d; udp: 1 + 2 + 10 + 0x6869 = 0x6876
        let mut p = udp(Ipv6Addr::LOCALHOST, Ipv6Addr::LOCALHOST, 1, 2, b"hi");
        let sum = udp_checksum(&p);
        assert_eq!(sum, !(0x1d + 0x6876u16));
        p[46..48].copy_from_slice(&sum.to_be_bytes());
        assert_eq!(udp_checksum(&p), 0xffff);
    }

    #[test]
    fn servfail_keeps_the_id_and_carries_nothing_else() {
        let r = servfail(Q).unwrap();
        assert_eq!(r, [0xab, 0xcd, 0x81, 0x02, 0, 0, 0, 0, 0, 0, 0, 0]);
        assert!(servfail(&Q[..11]).is_none(), "too short to be DNS");
        assert!(servfail(&r).is_none(), "a response gets no answer");
    }

    #[test]
    fn a_query_is_only_ever_sent_to_loopback() {
        let at = |s: &str| s.parse::<SocketAddr>().unwrap();
        assert_eq!(dial_addr(at("[::1]:5354")), Some(at("[::1]:5354")));
        assert_eq!(dial_addr(at("127.0.0.1:5354")), Some(at("127.0.0.1:5354")));
        assert_eq!(dial_addr(at("[::]:40000")), Some(at("[::1]:40000")));
        assert_eq!(dial_addr(at("0.0.0.0:40000")), Some(at("[::1]:40000")));
        for off_phone in ["1.1.1.1:53", "[2606:4700:4700::1111]:53", "192.168.1.1:53", "[fd00::53]:53"] {
            assert_eq!(dial_addr(at(off_phone)), None, "{off_phone}");
            assert!(!Resolver::serving(Some(at(off_phone))));
        }
        assert!(Resolver::serving(Some(at("[::1]:5354"))));
        assert!(!Resolver::serving(None));
    }

    fn collecting() -> (SharedSink, Receiver<Vec<u8>>) {
        let (tx, rx) = std::sync::mpsc::channel();
        let sink: PacketSink = Box::new(move |p: &[u8]| {
            let _ = tx.send(p.to_vec());
        });
        (Arc::new(Mutex::new(sink)), rx)
    }

    #[test]
    fn with_no_responder_a_query_gets_servfail_and_other_packets_pass() {
        let (sink, rx) = collecting();
        let r = Resolver::start(OWN, None, sink).unwrap();
        assert!(!r.take(&udp(OWN, Ipv6Addr::new(0xfd99, 0, 0, 0, 0, 0, 0, 7), 50123, 53, Q)), "not for the resolver");
        assert!(r.take(&udp(OWN, RESOLVER, 50123, 53, Q)));
        let p = rx.recv_timeout(Duration::from_secs(5)).expect("an answer");
        assert_eq!(&p[48..], servfail(Q).unwrap());
        assert_eq!(p[24..40], OWN.octets());
        assert_eq!(u16::from_be_bytes([p[42], p[43]]), 50123);
    }

    #[test]
    fn the_answer_is_the_responders_matched_by_id() {
        // A stand-in responder on loopback: first a stale answer with
        // another id, then the real one.
        let responder = UdpSocket::bind("[::1]:0").unwrap();
        let addr = responder.local_addr().unwrap();
        let served = std::thread::spawn(move || {
            let mut buf = [0u8; 512];
            let (n, from) = responder.recv_from(&mut buf).unwrap();
            responder.send_to(b"\x00\x01\x81\x80 stale answer", from).unwrap();
            let mut answer = buf[..n].to_vec();
            answer[2] |= 0x80;
            answer.extend_from_slice(b"ANSWER");
            responder.send_to(&answer, from).unwrap();
            buf[..n].to_vec()
        });
        let (sink, rx) = collecting();
        let r = Resolver::start(OWN, Some(addr), sink).unwrap();
        assert!(r.take(&udp(OWN, RESOLVER, 50123, 53, Q)));
        let p = rx.recv_timeout(Duration::from_secs(5)).expect("an answer");
        assert_eq!(served.join().unwrap(), Q, "the responder gets the DNS message alone");
        assert_eq!(&p[48..50], &Q[..2]);
        assert!(p.ends_with(b"ANSWER"), "the stale answer was handed over");
        assert_eq!(udp_checksum(&p), 0xffff);
    }

    #[test]
    fn a_silent_responder_means_servfail_not_a_hang() {
        let silent = UdpSocket::bind("[::1]:0").unwrap();
        let (sink, rx) = collecting();
        let r = Resolver::start(OWN, Some(silent.local_addr().unwrap()), sink).unwrap();
        assert!(r.take(&udp(OWN, RESOLVER, 50123, 53, Q)));
        let p = rx.recv_timeout(Duration::from_secs(5)).expect("an answer");
        assert_eq!(&p[48..], servfail(Q).unwrap());
    }

    #[test]
    fn no_answer_is_delivered_after_the_resolver_is_dropped() {
        let (sink, rx) = collecting();
        let r = Resolver::start(OWN, None, sink).unwrap();
        for _ in 0..10 {
            r.take(&udp(OWN, RESOLVER, 50123, 53, Q));
        }
        drop(r);
        let seen = rx.try_iter().count();
        assert!(seen <= 10);
        std::thread::sleep(Duration::from_millis(50));
        assert_eq!(rx.try_iter().count(), 0, "a callback ran after drop returned");
    }

    const SERVER: &str = "npub16d6rurpcv3f6800vzpkvqq94culd3ft7pvg6nu48luw2h06a3ghqltrc8x";

    #[test]
    fn a_dns_override_server_is_its_npubs_mesh_address() {
        let want = fips::fips_core::identity::PeerIdentity::from_npub(SERVER).unwrap().address().to_ipv6();
        assert_eq!(dns_override_server(&format!(" {SERVER} "), None), Some(want));
        assert_eq!(want.octets()[0], 0xfd, "a server must be on the mesh, inside the tunnel's route");
        assert_eq!(dns_override_server("npub1notakey", None), None);
        assert_eq!(dns_override_server("fd00::53", None), None);
    }

    /// The warm-up asks the responder for the server's own `.fips` name, which
    /// is what puts the server's key in the node's identity cache.
    #[test]
    fn a_dns_override_server_is_warmed_through_the_responder() {
        let responder = UdpSocket::bind("[::1]:0").unwrap();
        responder.set_read_timeout(Some(Duration::from_secs(2))).unwrap();
        let addr = responder.local_addr().unwrap();
        let asked = std::thread::spawn(move || {
            let mut buf = [0u8; 512];
            let (n, from) = responder.recv_from(&mut buf).unwrap();
            let _ = responder.send_to(&buf[..n], from);
            buf[..n].to_vec()
        });
        assert!(dns_override_server(SERVER, Some(addr)).is_some());
        let q = asked.join().unwrap();
        let mut name = vec![63u8];
        name.extend_from_slice(SERVER.as_bytes());
        name.extend_from_slice(&[4, b'f', b'i', b'p', b's', 0, 0, 28]);
        assert_eq!(&q[12..12 + name.len()], &name[..], "asked for <npub>.fips AAAA");
    }

    // ---- DNS override: cache, deadline, hold ----

    fn server(n: u16) -> Ipv6Addr {
        let a = Ipv6Addr::new(0xfdde, 0x5, 0, 0, 0, 0, 0, n);
        note_override_server(a);
        a
    }

    fn ask_msg(id: u16, name: &str) -> Vec<u8> {
        let mut q = id.to_be_bytes().to_vec();
        q.extend_from_slice(&[0x01, 0x00, 0, 1, 0, 0, 0, 0, 0, 0]);
        for l in name.split('.') {
            q.push(l.len() as u8);
            q.extend_from_slice(l.as_bytes());
        }
        q.extend_from_slice(&[0, 0, 1, 0, 1]);
        q
    }

    fn query(id: u16, name: &str) -> Query {
        Query { from: OWN, from_port: 40000 + id, payload: ask_msg(id, name) }
    }

    /// `q` answered: one A record with `ttl`, or rcode with an SOA saying `ttl`.
    fn reply(q: &[u8], rcode: u8, ttl: u32) -> Vec<u8> {
        let mut r = q.to_vec();
        r[2] |= 0x80;
        r[3] = 0x80 | rcode;
        let mut rr = vec![0xc0, 0x0c];
        if rcode == 0 && ttl != u32::MAX {
            r[7] = 1;
            rr.extend_from_slice(&[0, 1, 0, 1]);
            rr.extend_from_slice(&ttl.to_be_bytes());
            rr.extend_from_slice(&[0, 4, 192, 0, 2, 7]);
        } else if rcode == 0 || rcode == 3 {
            let ttl = if ttl == u32::MAX { 60 } else { ttl };
            r[9] = 1;
            rr.extend_from_slice(&[0, 6, 0, 1]);
            rr.extend_from_slice(&ttl.to_be_bytes());
            let data = [&[1, b'a', 0, 1, b'b', 0][..], &[0; 16], &ttl.to_be_bytes()].concat();
            rr.extend_from_slice(&(data.len() as u16).to_be_bytes());
            rr.extend_from_slice(&data);
        } else {
            rr.clear();
        }
        r.extend_from_slice(&rr);
        r
    }

    fn dns_of(p: &[u8]) -> &[u8] {
        &p[48..]
    }

    fn first_ttl(msg: &[u8]) -> u32 {
        ttl_at(msg, records(msg).unwrap()[0].0)
    }

    #[test]
    fn an_answer_is_kept_and_asked_again_within_its_ttl_answered_here() {
        let s = server(1);
        let mut f = Forwarder::default();
        let t0 = Instant::now();
        let q1 = query(1, "cache.example");
        assert_eq!(f.on_query(s, &q1, t0), Step { answer: None, to_server: true, watched: true }, "a miss goes to the server");
        let r = reply(&q1.payload, 0, 300);
        let out = f.on_reply(s, OWN, q1.from_port, &r, t0).unwrap();
        assert_eq!(out.len(), 1);
        assert_eq!(dns_of(&out[0]), r, "the server's answer, unchanged");
        assert_eq!(out[0][8..24], s.octets(), "from the server's address");

        // Upper case, another id and port, 100 s later.
        let q2 = Query { from: OWN, from_port: 40999, payload: ask_msg(2, "CACHE.example") };
        let step = f.on_query(s, &q2, t0 + Duration::from_secs(100));
        assert!(!step.to_server, "a cache hit must not go to the server");
        let p = step.answer.expect("answered here");
        assert_eq!(p[8..24], s.octets(), "as if from the server");
        assert_eq!(u16::from_be_bytes([p[42], p[43]]), 40999);
        assert_eq!(udp_checksum(&p), 0xffff);
        let m = dns_of(&p);
        assert_eq!(&m[..2], &[0, 2], "with the new query's id");
        assert_eq!(first_ttl(m), 200, "and the TTL that is left");
        assert_eq!(f.next_deadline(), None, "nothing left waiting");
    }

    #[test]
    fn past_its_ttl_a_real_answer_is_served_stale_and_refreshed() {
        let s = server(2);
        let mut f = Forwarder::default();
        let t0 = Instant::now();
        let q1 = query(1, "stale.example");
        f.on_query(s, &q1, t0);
        f.on_reply(s, OWN, q1.from_port, &reply(&q1.payload, 0, 60), t0).unwrap();

        let t1 = t0 + Duration::from_secs(600);
        let q2 = query(2, "stale.example");
        let step = f.on_query(s, &q2, t1);
        let m = dns_of(step.answer.as_ref().expect("served at once")).to_vec();
        assert_eq!(&m[..2], &[0, 2]);
        assert_eq!(first_ttl(&m), STALE_TTL, "a stale answer goes out with 30 s");
        assert!(step.to_server, "and the query goes on to refresh it");

        // A second ask while that refresh is out is answered and not sent.
        let q3 = query(3, "stale.example");
        let step = f.on_query(s, &q3, t1);
        assert!(step.answer.is_some() && !step.to_server, "one refresh at a time");

        // A failed refresh keeps the answer; the phone never sees it.
        assert_eq!(f.on_reply(s, OWN, q2.from_port, &reply(&q2.payload, 2, 0), t1), Some(vec![]));
        let q4 = query(4, "stale.example");
        assert!(f.on_query(s, &q4, t1).answer.is_some(), "SERVFAIL replaced the kept answer");

        // A real refresh lands in the cache only, and is fresh again.
        assert_eq!(f.on_reply(s, OWN, q4.from_port, &reply(&q4.payload, 0, 120), t1), Some(vec![]));
        let q5 = query(5, "stale.example");
        let step = f.on_query(s, &q5, t1 + Duration::from_secs(20));
        assert!(!step.to_server);
        assert_eq!(first_ttl(dns_of(&step.answer.unwrap())), 100);

        // Too old to serve: a miss.
        let q6 = query(6, "stale.example");
        let step = f.on_query(s, &q6, t1 + Duration::from_secs(120) + STALE_FOR);
        assert_eq!(step, Step { answer: None, to_server: true, watched: true });
    }

    #[test]
    fn negative_answers_are_kept_for_their_soa_time_but_never_served_stale() {
        let s = server(3);
        let mut f = Forwarder::default();
        let t0 = Instant::now();
        let q1 = query(1, "nope.example");
        f.on_query(s, &q1, t0);
        f.on_reply(s, OWN, q1.from_port, &reply(&q1.payload, 3, 30), t0).unwrap();
        let step = f.on_query(s, &query(2, "nope.example"), t0 + Duration::from_secs(10));
        assert_eq!(dns_of(&step.answer.unwrap())[3] & 0x0f, 3, "NXDOMAIN from the cache");
        let step = f.on_query(s, &query(3, "nope.example"), t0 + Duration::from_secs(31));
        assert_eq!(step, Step { answer: None, to_server: true, watched: true }, "a negative is not served stale");
        // SERVFAIL and truncated answers are not kept at all.
        assert_eq!(cacheable(&reply(&q1.payload, 2, 0)), None);
        let mut tc = reply(&q1.payload, 0, 300);
        tc[2] |= 0x02;
        assert_eq!(cacheable(&tc), None);
    }

    #[test]
    fn a_server_that_does_not_answer_in_1_5_s_means_servfail() {
        let s = server(4);
        let mut f = Forwarder::default();
        let t0 = Instant::now();
        let q = query(7, "slow.example");
        assert!(f.on_query(s, &q, t0).watched);
        assert_eq!(f.next_deadline(), Some(t0 + ANSWER_DEADLINE));
        assert!(f.sweep(t0 + ANSWER_DEADLINE - Duration::from_millis(1)).is_empty(), "too soon");
        let out = f.sweep(t0 + ANSWER_DEADLINE);
        assert_eq!(out.len(), 1);
        assert_eq!(dns_of(&out[0]), servfail(&q.payload).unwrap());
        assert_eq!(out[0][8..24], s.octets(), "from the server the phone asked");
        assert_eq!(u16::from_be_bytes([out[0][42], out[0][43]]), q.from_port);
        assert!(f.sweep(t0 + ANSWER_DEADLINE * 2).is_empty(), "once");

        // Its late answer is kept for the retry, not handed to the phone.
        let late = reply(&q.payload, 0, 300);
        assert_eq!(f.on_reply(s, OWN, q.from_port, &late, t0 + ANSWER_DEADLINE * 2), Some(vec![]));
        assert!(f.on_query(s, &query(8, "slow.example"), t0 + ANSWER_DEADLINE * 2).answer.is_some());
        assert!(f.sweep(t0 + ANSWER_DEADLINE + LATE_FOR).is_empty());
        assert_eq!(f.next_deadline(), None, "late watches are forgotten");
    }

    #[test]
    fn a_fast_negative_waits_while_another_server_is_asked() {
        let (a, b) = (server(5), server(6));
        let mut f = Forwarder::default();
        let t0 = Instant::now();
        let qa = query(1, "held.example");
        let qb = query(2, "held.example");
        f.on_query(a, &qa, t0);
        f.on_query(b, &qb, t0);
        assert_eq!(f.on_reply(a, OWN, qa.from_port, &reply(&qa.payload, 3, 30), t0), Some(vec![]), "held");
        let real = reply(&qb.payload, 0, 300);
        let out = f.on_reply(b, OWN, qb.from_port, &real, t0).unwrap();
        assert_eq!(out.len(), 2, "the real answer, and in place of the held one");
        assert_eq!(dns_of(&out[0]), real);
        let instead = &out[1];
        assert_eq!(instead[8..24], a.octets());
        assert_eq!(u16::from_be_bytes([instead[42], instead[43]]), qa.from_port);
        assert_eq!(&dns_of(instead)[..2], &[0, 1], "with the held query's id");
        assert_eq!(dns_of(instead)[3] & 0x0f, 0, "the real answer beat NXDOMAIN");
        assert!(f.sweep(t0 + ANSWER_DEADLINE).is_empty(), "nothing more for the phone");
    }

    #[test]
    fn a_held_negative_goes_when_the_other_server_stays_silent() {
        let (a, b) = (server(7), server(8));
        let mut f = Forwarder::default();
        let t0 = Instant::now();
        let qa = query(1, "silent.example");
        let qb = query(2, "silent.example");
        f.on_query(a, &qa, t0);
        f.on_query(b, &qb, t0 + Duration::from_millis(100));
        let neg = reply(&qa.payload, 2, 0);
        assert_eq!(f.on_reply(a, OWN, qa.from_port, &neg, t0), Some(vec![]));
        // a's own deadline hands over what it holds.
        let out = f.sweep(t0 + ANSWER_DEADLINE);
        assert_eq!(out.len(), 1);
        assert_eq!(dns_of(&out[0]), neg);
        let out = f.sweep(t0 + Duration::from_millis(100) + ANSWER_DEADLINE);
        assert_eq!(dns_of(&out[0]), servfail(&qb.payload).unwrap());
    }

    #[test]
    fn the_other_servers_silence_ends_the_hold() {
        let (a, b) = (server(9), server(10));
        let mut f = Forwarder::default();
        let t0 = Instant::now();
        let qa = query(1, "ends.example");
        let qb = query(2, "ends.example");
        f.on_query(b, &qb, t0);
        f.on_query(a, &qa, t0 + Duration::from_millis(800));
        let neg = reply(&qa.payload, 3, 30);
        f.on_reply(a, OWN, qa.from_port, &neg, t0 + Duration::from_millis(900)).unwrap();
        let out = f.sweep(t0 + ANSWER_DEADLINE);
        assert_eq!(out.len(), 2, "b's SERVFAIL, and a's NXDOMAIN released with it");
        assert!(out.iter().any(|p| p[8..24] == a.octets() && dns_of(p) == neg));
    }

    #[test]
    fn with_one_server_a_negative_goes_straight_through() {
        let s = server(11);
        let mut f = Forwarder::default();
        let t0 = Instant::now();
        let q = query(1, "one.example");
        f.on_query(s, &q, t0);
        let neg = reply(&q.payload, 3, 30);
        let out = f.on_reply(s, OWN, q.from_port, &neg, t0).unwrap();
        assert_eq!(out.len(), 1);
        assert_eq!(dns_of(&out[0]), neg);
    }

    #[test]
    fn replies_nobody_waits_for_pass_and_wrong_questions_are_dropped() {
        let s = server(12);
        let mut f = Forwarder::default();
        let t0 = Instant::now();
        let q = query(1, "right.example");
        assert_eq!(f.on_reply(s, OWN, q.from_port, &reply(&q.payload, 0, 300), t0), None, "not watched: hand it on");
        f.on_query(s, &q, t0);
        let mut wrong = reply(&ask_msg(1, "wrong.example"), 0, 300);
        wrong[..2].copy_from_slice(&[0, 1]);
        assert_eq!(f.on_reply(s, OWN, q.from_port, &wrong, t0), Some(vec![]), "dropped");
        assert_eq!(f.cached(), 0, "and not kept");
        let other = Ipv6Addr::new(0xfd12, 0, 0, 0, 0, 0, 0, 9);
        assert_eq!(f.on_reply(s, other, q.from_port, &reply(&q.payload, 0, 300), t0), None, "to another address");
        assert_eq!(f.on_reply(s, OWN, q.from_port, &reply(&q.payload, 0, 300), t0).unwrap().len(), 1);
    }

    #[test]
    fn the_cache_has_a_size() {
        let s = server(13);
        let mut f = Forwarder::default();
        let t0 = Instant::now();
        for i in 0..(CACHE_ENTRIES + 10) as u16 {
            let q = query(i, &format!("n{i}.example"));
            f.on_query(s, &q, t0 + Duration::from_millis(i.into()));
            f.on_reply(s, OWN, q.from_port, &reply(&q.payload, 0, 300), t0 + Duration::from_millis(i.into())).unwrap();
        }
        assert_eq!(f.cached(), CACHE_ENTRIES);
        assert!(f.on_query(s, &query(1, "n0.example"), t0).to_server, "the oldest went");
    }

    #[test]
    fn ttls_are_rewritten_through_compressed_names_and_opt_is_left() {
        let q = ask_msg(1, "opt.example");
        let mut r = reply(&q, 0, 300);
        r[11] = 1;
        r.extend_from_slice(&[0, 0, 41, 0x04, 0xd0, 0x00, 0x00, 0x80, 0x00, 0, 0]);
        assert_eq!(cacheable(&r), Some((300, true)));
        let m = answer_from(&r, &ask_msg(9, "opt.example"), |_| 5).unwrap();
        let recs = records(&m).unwrap();
        assert_eq!(ttl_at(&m, recs[0].0), 5);
        assert_eq!(ttl_at(&m, recs[1].0), 0x0000_8000, "OPT flags untouched");
        assert!(records(&r[..r.len() - 3]).is_none(), "a cut message does not parse");
    }

    /// Nothing for a DNS override server ever leaves except into the mesh to
    /// that server, unchanged, and no other DNS is touched.
    #[test]
    fn override_dns_never_leaks_and_other_dns_is_left_alone() {
        let s = server(14);
        let (sink, rx) = collecting();
        let r = Resolver::start(OWN, None, sink.clone()).unwrap();
        let q = ask_msg(0x77, "leak.example");
        let pkt = udp(OWN, s, 51000, 53, &q);
        assert!(!r.take(&pkt), "a miss goes on into the mesh, as written");
        assert_eq!(override_query_of(&pkt, OWN).unwrap().0, s, "addressed to the server");
        // Plain DNS to an address that is no override server: not ours.
        for plain in [Ipv6Addr::new(0x2001, 0x4860, 0x4860, 0, 0, 0, 0, 0x8888), Ipv6Addr::new(0xfd99, 0, 0, 0, 0, 0, 0, 7)] {
            assert!(!r.take(&udp(OWN, plain, 51001, 53, &q)), "{plain}");
            assert!(override_query_of(&udp(OWN, plain, 51001, 53, &q), OWN).is_none());
        }
        let t0 = Instant::now();
        let p = rx.recv_timeout(Duration::from_secs(5)).expect("SERVFAIL");
        let waited = t0.elapsed();
        assert!(waited <= ANSWER_DEADLINE + Duration::from_millis(400), "{waited:?}");
        assert_eq!(p[8..24], s.octets());
        assert_eq!(dns_of(&p), servfail(&q).unwrap());
        assert!(rx.recv_timeout(Duration::from_millis(600)).is_err(), "only the one answer, and none for plain DNS");
    }

    /// Through the packet path: the server's reply comes in on the pump's
    /// `deliver`, and the next ask is answered by the worker.
    #[test]
    fn a_reply_from_the_mesh_is_kept_and_the_next_ask_answered_here() {
        let s = server(15);
        let (sink, rx) = collecting();
        let r = Resolver::start(OWN, None, sink.clone()).unwrap();
        let q1 = ask_msg(0x11, "pump.example");
        assert!(!r.take(&udp(OWN, s, 52000, 53, &q1)));
        let answer = reply(&q1, 0, 300);
        let from_mesh = reply_from(s, OWN, 52000, &answer);
        deliver(&sink, &from_mesh);
        assert_eq!(rx.recv_timeout(Duration::from_secs(1)).unwrap(), from_mesh, "handed on unchanged");
        let q2 = ask_msg(0x12, "pump.example");
        assert!(r.take(&udp(OWN, s, 52001, 53, &q2)), "a hit is answered here, not sent");
        let p = rx.recv_timeout(Duration::from_secs(1)).expect("from the cache");
        assert_eq!(&dns_of(&p)[..2], &[0, 0x12]);
        assert!(rx.recv_timeout(Duration::from_secs(2)).is_err(), "no SERVFAIL after the real answer");
        drop(r);
        // With the resolver gone the pump hands everything on as it is.
        deliver(&sink, &from_mesh);
        assert_eq!(rx.recv_timeout(Duration::from_secs(1)).unwrap(), from_mesh);
    }
}
