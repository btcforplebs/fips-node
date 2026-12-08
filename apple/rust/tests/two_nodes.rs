//! Real nodes on loopback UDP, through the public Rust API the C ABI wraps:
//! a packet the phone hands to node A comes out of node B's callback, and
//! the reply goes back; control, status, key checks and stop are exercised
//! on running nodes.

use std::net::{Ipv6Addr, UdpSocket};
use std::sync::mpsc::{Receiver, channel};
use std::time::{Duration, Instant};

use fipsnode::{FipsNode, SendError, generate_nsec, npub_of};

fn free_udp_port() -> u16 {
    UdpSocket::bind("127.0.0.1:0").unwrap().local_addr().unwrap().port()
}

/// A local node: no Nostr, no DNS, loopback UDP, and `peers` as given.
fn yaml(port: u16, peers: &str) -> String {
    format!(
        r#"node:
  leaf_only: true
  rendezvous:
    nostr:
      enabled: false
dns:
  enabled: false
transports:
  udp:
    bind_addr: "127.0.0.1:{port}"
{peers}"#
    )
}

fn dial(npub: &str, port: u16) -> String {
    format!(
        "peers:\n  - npub: \"{npub}\"\n    addresses:\n      - transport: udp\n        addr: \"127.0.0.1:{port}\"\n    connect_policy: auto_connect\n"
    )
}

/// An IPv6/UDP packet from `src` to `dst`, port 9, carrying `payload`.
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

fn sink() -> (fipsnode::PacketSink, Receiver<Vec<u8>>) {
    let (tx, rx) = channel();
    (Box::new(move |p: &[u8]| { let _ = tx.send(p.to_vec()); }), rx)
}

/// Send `payload` from `from` to `to` until `to_rx` shows it, or `within` passes.
fn reach(from: &FipsNode, to: &FipsNode, to_rx: &Receiver<Vec<u8>>, payload: &[u8], within: Duration) -> bool {
    let end = Instant::now() + within;
    while Instant::now() < end {
        let _ = from.send_packet(&packet(from.address(), to.address(), payload));
        let poll_end = Instant::now() + Duration::from_millis(250);
        while let Some(left) = poll_end.checked_duration_since(Instant::now()) {
            match to_rx.recv_timeout(left) {
                Ok(p) if p.len() >= 48 && p[8..24] == from.address().octets() && &p[48..] == payload => return true,
                Ok(_) => {}
                Err(_) => break,
            }
        }
    }
    false
}

struct Pair {
    a: FipsNode,
    a_rx: Receiver<Vec<u8>>,
    b: FipsNode,
    b_rx: Receiver<Vec<u8>>,
}

fn pair() -> Pair {
    let (a_nsec, b_nsec) = (generate_nsec(), generate_nsec());
    let (a_port, b_port) = (free_udp_port(), free_udp_port());
    let (b_sink, b_rx) = sink();
    let b = FipsNode::start(&b_nsec, &yaml(b_port, "peers: []\n"), b_sink).expect("start b");
    let (a_sink, a_rx) = sink();
    let a = FipsNode::start(&a_nsec, &yaml(a_port, &dial(&npub_of(&b_nsec).unwrap(), b_port)), a_sink).expect("start a");
    assert_eq!(a.npub(), npub_of(&a_nsec).unwrap(), "node runs as the key it was given");
    Pair { a, a_rx, b, b_rx }
}

#[test]
fn packets_cross_the_mesh_both_ways_and_control_sees_the_peer() {
    let Pair { a, a_rx, b, b_rx } = pair();
    assert!(reach(&a, &b, &b_rx, b"ping", Duration::from_secs(20)), "A's packet never came out of B");
    assert!(reach(&b, &a, &a_rx, b"pong", Duration::from_secs(10)), "B's reply never came out of A");

    let sa = a.status();
    assert!(sa.running && sa.packets_to_mesh > 0 && sa.packets_from_mesh > 0, "{sa:?}");
    assert_eq!(sa.address.as_deref(), Some(a.address().to_string().as_str()));
    assert!(sa.mtu.unwrap() >= 1280, "{sa:?}");

    // show_peers on A lists B; the pass-through returns the node's own data.
    // Reads come from snapshots the node publishes on its tick, so B can be
    // missing for a moment after the session is up.
    let end = Instant::now() + Duration::from_secs(10);
    let peers = loop {
        let peers = a.control("show_peers", serde_json::Value::Null, Duration::from_secs(5)).unwrap();
        if peers.to_string().contains(b.npub()) || Instant::now() > end {
            break peers;
        }
        std::thread::sleep(Duration::from_millis(250));
    };
    assert!(peers.to_string().contains(b.npub()), "B not in A's show_peers: {peers}");
    a.control("show_status", serde_json::Value::Null, Duration::from_secs(5)).unwrap();

    // Commands outside the list never reach the node.
    let e = a.control("add_peer", serde_json::json!({ "npub": b.npub() }), Duration::from_secs(5)).unwrap_err();
    assert!(format!("{e:#}").contains("not allowed"), "{e:#}");
    assert!(a.control("show_peers", serde_json::json!([1]), Duration::from_secs(1)).is_err(), "params must be an object");

    a.network_changed();
    a.stop();
    b.stop();
}

#[test]
fn send_refuses_what_is_not_ipv6() {
    let nsec = generate_nsec();
    let (s, _rx) = sink();
    let n = FipsNode::start(&nsec, &yaml(free_udp_port(), "peers: []\n"), s).unwrap();
    assert_eq!(n.send_packet(&[0x45; 60]), Err(SendError::NotIpv6), "IPv4");
    assert_eq!(n.send_packet(&[0x60; 39]), Err(SendError::NotIpv6), "short");
    assert_eq!(n.status().rejected_to_mesh, 2);
    // A packet to an unknown mesh address is accepted and answered with
    // ICMPv6 unreachable, not dropped silently.
    let unknown: Ipv6Addr = "fd12:3456:789a::1".parse().unwrap();
    assert_eq!(n.send_packet(&packet(n.address(), unknown, b"x")), Ok(()));
    let icmp = _rx.recv_timeout(Duration::from_secs(5)).expect("no ICMPv6 answer");
    assert_eq!(icmp[6], 58, "next header is ICMPv6: {icmp:?}");
    assert_eq!(icmp[40], 1, "Destination Unreachable");
}

#[test]
fn bad_config_and_bad_key_do_not_start() {
    let (s, _) = sink();
    assert!(FipsNode::start("nsec1nope", "", s).is_err());
    let (s, _) = sink();
    let e = FipsNode::start(&generate_nsec(), "node:\n  identity:\n    nsec: x\n", s).err().expect("refused");
    assert!(format!("{e:#}").contains("mesh key"), "{e:#}");
}

#[test]
fn restart_keeps_the_npub_and_the_port_is_free_after_stop() {
    let nsec = generate_nsec();
    let port = free_udp_port();
    let (s, _) = sink();
    let n = FipsNode::start(&nsec, &yaml(port, "peers: []\n"), s).unwrap();
    let first = n.npub().to_string();
    drop(n);
    let (s, _) = sink();
    let n = FipsNode::start(&nsec, &yaml(port, "peers: []\n"), s).expect("same port after stop");
    assert_eq!(n.npub(), first);
}
