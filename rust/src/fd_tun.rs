//! A fipsnode node on a TUN file descriptor: the Android VpnService's.
//!
//! The node's packets for the phone are written to the fd from fipsnode's
//! pump thread; a reader thread here reads the fd and hands each packet to
//! the node. The fd is ours from `start` on and closed by `stop`.

use std::os::fd::{FromRawFd, OwnedFd, AsRawFd, RawFd};
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::thread::JoinHandle;

use anyhow::{Context, Result};
use fipsnode::FipsNode;

/// How long the reader waits in `poll` before it looks at its stop flag.
const POLL_MS: i32 = 200;
/// Larger than any packet a TUN with MTU <= 65535 delivers.
const READ_BUF: usize = 65536;

pub struct FdNode {
    node: Arc<FipsNode>,
    stop: Arc<AtomicBool>,
    reader: Option<JoinHandle<()>>,
    write_errors: Arc<AtomicU64>,
    _fd: OwnedFd,
}

impl FdNode {
    /// Start a node as `nsec` with `yaml` on the TUN `fd`, which this takes
    /// over (closed on stop, and on a failed start).
    pub fn start(nsec: &str, yaml: &str, fd: RawFd) -> Result<Self> {
        anyhow::ensure!(fd >= 0, "no TUN fd");
        // SAFETY: the caller hands the fd over (Android's detachFd()).
        let fd = unsafe { OwnedFd::from_raw_fd(fd) };
        // The writer gets its own descriptor, so the pump never shares one
        // with the reader's poll.
        let write_fd = fd.try_clone().context("dup TUN fd")?;
        let write_errors = Arc::new(AtomicU64::new(0));
        let errors = write_errors.clone();
        let sink = Box::new(move |pkt: &[u8]| {
            // SAFETY: a valid fd we own for the sink's life; `pkt` is readable.
            let n = unsafe { libc::write(write_fd.as_raw_fd(), pkt.as_ptr().cast(), pkt.len()) };
            if n < 0 || n as usize != pkt.len() {
                errors.fetch_add(1, Ordering::Relaxed);
            }
        });
        let node = Arc::new(FipsNode::start(nsec, yaml, sink)?);
        let stop = Arc::new(AtomicBool::new(false));
        let reader = {
            let node = node.clone();
            let stop = stop.clone();
            let read_fd = fd.as_raw_fd();
            std::thread::Builder::new().name("fipsnode-tun-read".into()).spawn(move || read_loop(read_fd, &node, &stop))?
        };
        Ok(Self { node, stop, reader: Some(reader), write_errors, _fd: fd })
    }

    pub fn node(&self) -> &FipsNode {
        &self.node
    }

    /// Status JSON: fipsnode's, plus TUN write failures.
    pub fn status_json(&self) -> String {
        let mut v = serde_json::to_value(self.node.status()).unwrap_or_default();
        if let Some(o) = v.as_object_mut() {
            o.insert("tun_write_errors".into(), self.write_errors.load(Ordering::Relaxed).into());
        }
        v.to_string()
    }
}

fn read_loop(fd: RawFd, node: &FipsNode, stop: &AtomicBool) {
    let mut buf = vec![0u8; READ_BUF];
    while !stop.load(Ordering::Relaxed) {
        let mut pfd = libc::pollfd { fd, events: libc::POLLIN, revents: 0 };
        // SAFETY: one valid pollfd.
        let r = unsafe { libc::poll(&mut pfd, 1, POLL_MS) };
        if r < 0 {
            if std::io::Error::last_os_error().kind() == std::io::ErrorKind::Interrupted {
                continue;
            }
            break;
        }
        if r == 0 {
            continue;
        }
        if pfd.revents & (libc::POLLERR | libc::POLLHUP | libc::POLLNVAL) != 0 && pfd.revents & libc::POLLIN == 0 {
            break;
        }
        // SAFETY: `buf` is writable for its length.
        let n = unsafe { libc::read(fd, buf.as_mut_ptr().cast(), buf.len()) };
        if n < 0 {
            let e = std::io::Error::last_os_error();
            if matches!(e.kind(), std::io::ErrorKind::Interrupted | std::io::ErrorKind::WouldBlock) {
                continue;
            }
            break;
        }
        if n == 0 {
            break;
        }
        // IPv4 (the VpnService routes only fd00::/8, but a stray one is
        // counted as rejected) and a full queue are the node's to count.
        let _ = node.send_packet(&buf[..n as usize]);
    }
}

impl Drop for FdNode {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Relaxed);
        if let Some(r) = self.reader.take() {
            let _ = r.join();
        }
        // The node (the last Arc) stops here, then the fds close.
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::{Ipv6Addr, UdpSocket};
    use std::time::{Duration, Instant};

    /// A datagram socketpair stands in for the TUN: one packet per read, as
    /// a TUN gives. Returns (our end, the node's end).
    fn fake_tun() -> (OwnedFd, RawFd) {
        let mut fds = [0; 2];
        // SAFETY: two out slots.
        assert_eq!(unsafe { libc::socketpair(libc::AF_UNIX, libc::SOCK_DGRAM, 0, fds.as_mut_ptr()) }, 0);
        (unsafe { OwnedFd::from_raw_fd(fds[0]) }, fds[1])
    }

    fn yaml(port: u16, peers: &str) -> String {
        format!(
            "node:\n  rendezvous:\n    nostr:\n      enabled: false\ndns:\n  enabled: false\ntransports:\n  udp:\n    bind_addr: \"127.0.0.1:{port}\"\n{peers}"
        )
    }

    fn free_port() -> u16 {
        UdpSocket::bind("127.0.0.1:0").unwrap().local_addr().unwrap().port()
    }

    fn packet(src: Ipv6Addr, dst: Ipv6Addr, payload: &[u8]) -> Vec<u8> {
        let udp_len = 8 + payload.len();
        let mut p = vec![0u8; 40 + udp_len];
        p[0] = 0x60;
        p[4..6].copy_from_slice(&(udp_len as u16).to_be_bytes());
        p[6] = 17;
        p[7] = 64;
        p[8..24].copy_from_slice(&src.octets());
        p[24..40].copy_from_slice(&dst.octets());
        p[40..42].copy_from_slice(&40000u16.to_be_bytes());
        p[42..44].copy_from_slice(&9u16.to_be_bytes());
        p[44..46].copy_from_slice(&(udp_len as u16).to_be_bytes());
        p[48..].copy_from_slice(payload);
        p
    }

    fn send(fd: &OwnedFd, p: &[u8]) {
        let n = unsafe { libc::write(fd.as_raw_fd(), p.as_ptr().cast(), p.len()) };
        assert_eq!(n as usize, p.len());
    }

    /// Read packets from our end of the fake TUN until `want` matches.
    fn recv_until(fd: &OwnedFd, within: Duration, want: impl Fn(&[u8]) -> bool) -> bool {
        let end = Instant::now() + within;
        let mut buf = vec![0u8; READ_BUF];
        while Instant::now() < end {
            let mut pfd = libc::pollfd { fd: fd.as_raw_fd(), events: libc::POLLIN, revents: 0 };
            if unsafe { libc::poll(&mut pfd, 1, 100) } <= 0 {
                continue;
            }
            let n = unsafe { libc::read(fd.as_raw_fd(), buf.as_mut_ptr().cast(), buf.len()) };
            if n > 0 && want(&buf[..n as usize]) {
                return true;
            }
        }
        false
    }

    #[test]
    fn a_packet_written_to_the_tun_is_answered_on_the_tun() {
        let (ours, theirs) = fake_tun();
        let n = FdNode::start(&fipsnode::generate_nsec(), &yaml(free_port(), "peers: []\n"), theirs).unwrap();
        let me = n.node().address();
        // An unknown mesh destination: the node answers ICMPv6 unreachable.
        send(&ours, &packet(me, "fd12:3456:789a::1".parse().unwrap(), b"x"));
        assert!(recv_until(&ours, Duration::from_secs(5), |p| p.len() > 40 && p[6] == 58 && p[40] == 1), "no ICMPv6 on the TUN");
        let s: serde_json::Value = serde_json::from_str(&n.status_json()).unwrap();
        assert_eq!(s["packets_to_mesh"], 1);
        assert!(s["packets_from_mesh"].as_u64().unwrap() >= 1, "{s}");
        assert_eq!(s["tun_write_errors"], 0);
    }

    #[test]
    fn two_fd_nodes_carry_a_packet_tun_to_tun() {
        let (a_tun, a_fd) = fake_tun();
        let (b_tun, b_fd) = fake_tun();
        let (a_nsec, b_nsec) = (fipsnode::generate_nsec(), fipsnode::generate_nsec());
        let b_port = free_port();
        let b = FdNode::start(&b_nsec, &yaml(b_port, "peers: []\n"), b_fd).unwrap();
        let dial = format!(
            "peers:\n  - npub: \"{}\"\n    addresses:\n      - transport: udp\n        addr: \"127.0.0.1:{b_port}\"\n    connect_policy: auto_connect\n",
            fipsnode::npub_of(&b_nsec).unwrap()
        );
        let a = FdNode::start(&a_nsec, &yaml(free_port(), &dial), a_fd).unwrap();
        let (src, dst) = (a.node().address(), b.node().address());
        let end = Instant::now() + Duration::from_secs(20);
        let mut got = false;
        while !got && Instant::now() < end {
            send(&a_tun, &packet(src, dst, b"over the mesh"));
            got = recv_until(&b_tun, Duration::from_millis(300), |p| p.len() > 48 && p[8..24] == src.octets() && &p[48..] == b"over the mesh");
        }
        assert!(got, "A's TUN packet never came out of B's TUN");
    }

    /// The Kotlin app's starter config (`NodeConfig.STARTER_YAML`), rebuilt
    /// from the Kotlin source: the `|`-margin lines, with the relay list
    /// substituted as Kotlin would.
    pub(crate) fn kotlin_starter_yaml() -> String {
        const KT: &str = include_str!("../../android/app/src/main/java/com/havenapp/fipsnode/config/NodeConfig.kt");
        let relays_at = KT.find("STARTER_RELAYS = listOf(").expect("STARTER_RELAYS") + "STARTER_RELAYS = listOf(".len();
        let relays: Vec<&str> = KT[relays_at..KT[relays_at..].find(')').unwrap() + relays_at]
            .split(',')
            .map(|r| r.trim().trim_matches('"'))
            .collect();
        let list = relays.iter().map(|r| format!("\"{r}\"")).collect::<Vec<_>>().join(", ");
        let start = KT.find("STARTER_YAML: String = \"\"\"").expect("STARTER_YAML");
        let body = &KT[start..];
        let body = &body[body.find('\n').unwrap() + 1..body.find("\"\"\".trimMargin()").unwrap()];
        let mut out = String::new();
        for line in body.lines() {
            let Some(rest) = line.trim_start().strip_prefix('|') else { continue };
            out.push_str(&rest.replace("${STARTER_RELAYS.joinToString(\", \") { \"\\\"$it\\\"\" }}", &list));
            out.push('\n');
        }
        out
    }

    /// The starter config is valid, has a transport, passes the app rules,
    /// and starts a node (port freed and Nostr off, so the test needs no
    /// network). An empty config does not start: that is why it exists.
    #[test]
    fn the_apps_starter_config_starts() {
        let yaml = kotlin_starter_yaml();
        assert!(yaml.contains("policy: open\n") && yaml.contains("\"0.0.0.0:0\"") && yaml.contains("wss://relay.primal.net"), "{yaml}");
        assert!(!yaml.contains("${"), "unsubstituted Kotlin template: {yaml}");
        assert_eq!(crate::rules::problem(&yaml), None);
        fipsnode::config::parse(&yaml).expect("the app's starter config is valid");
        let local = yaml
            .replace("0.0.0.0:0", "127.0.0.1:0")
            .replace("      enabled: true\n", "      enabled: false\n")
            .replace("    advertise_on_nostr: true\n", "    advertise_on_nostr: false\n");
        assert_ne!(local, yaml);
        let (_ours, theirs) = fake_tun();
        FdNode::start(&fipsnode::generate_nsec(), &local, theirs).expect("the app's starter config starts");
        let (_ours, theirs) = fake_tun();
        let e = FdNode::start(&fipsnode::generate_nsec(), "", theirs).err().expect("empty config has no transport");
        assert!(format!("{e:#}").contains("transport"), "{e:#}");
    }

    #[test]
    fn stop_closes_the_fd_and_a_bad_start_takes_it_too() {
        let (ours, theirs) = fake_tun();
        let n = FdNode::start(&fipsnode::generate_nsec(), &yaml(free_port(), "peers: []\n"), theirs).unwrap();
        drop(n);
        // Peer end closed: a datagram write to ours now fails.
        let r = unsafe { libc::write(ours.as_raw_fd(), [0x60u8; 40].as_ptr().cast(), 40) };
        assert!(r < 0, "the node's end is still open after stop");

        let (ours, theirs) = fake_tun();
        assert!(FdNode::start("nsec1bad", "", theirs).is_err());
        let r = unsafe { libc::write(ours.as_raw_fd(), [0x60u8; 40].as_ptr().cast(), 40) };
        assert!(r < 0, "a failed start left the fd open");
        assert!(FdNode::start("x", "", -1).is_err());
    }
}
