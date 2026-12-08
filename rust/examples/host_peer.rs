//! A FIPS node on this computer for the emulator to find and ping, so the
//! app's peer list and data path can be checked without another device.
//! From Tidy's host_peer (fips-node-android-tidy c2f8da8), plus rendezvous.
//!
//!   cargo run --example host_peer               # zero-setup proof: finds and is found
//!                                               # through relay.primal.net + relay.btcforplebs.com
//!   cargo run --example host_peer -- --direct 2121   # no relays, UDP 0.0.0.0:2121 (emulator: 10.0.2.2)
//!
//! It prints its npub and mesh address, answers pings (ICMPv6 echo) sent to
//! its mesh address, and prints its peers every 10 s. Ctrl-C stops it. It is
//! a test helper: nothing in the app names this machine or its address.

use std::sync::mpsc::{RecvTimeoutError, channel};
use std::time::{Duration, Instant};

use fipsnode::{FipsNode, generate_nsec};

/// The echo reply for an ICMPv6 echo request, or None for anything else.
fn echo_reply(p: &[u8]) -> Option<Vec<u8>> {
    if p.len() < 48 || p[0] >> 4 != 6 || p[6] != 58 || p[40] != 128 {
        return None;
    }
    let mut r = p.to_vec();
    let (src, dst) = (p[8..24].to_vec(), p[24..40].to_vec());
    r[8..24].copy_from_slice(&dst);
    r[24..40].copy_from_slice(&src);
    r[7] = 64;
    r[40] = 129;
    r[42] = 0;
    r[43] = 0;
    let len = (r.len() - 40) as u32;
    let mut sum: u32 = 0;
    let mut add = |bytes: &[u8]| {
        for c in bytes.chunks(2) {
            sum += u32::from(c[0]) << 8 | u32::from(*c.get(1).unwrap_or(&0));
        }
    };
    add(&r[8..40]);
    add(&len.to_be_bytes());
    add(&[0, 0, 0, 58]);
    add(&r[40..]);
    while sum >> 16 != 0 {
        sum = (sum & 0xffff) + (sum >> 16);
    }
    r[42..44].copy_from_slice(&(!(sum as u16)).to_be_bytes());
    Some(r)
}

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let yaml = if args.first().map(String::as_str) == Some("--direct") {
        let port: u16 = args.get(1).and_then(|p| p.parse().ok()).unwrap_or(2121);
        format!(
            "node:\n  rendezvous:\n    nostr:\n      enabled: false\ndns:\n  enabled: false\ntransports:\n  udp:\n    bind_addr: \"0.0.0.0:{port}\"\npeers: []\n"
        )
    } else {
        // The same discovery settings as the app's starter config.
        "node:\n  rendezvous:\n    nostr:\n      enabled: true\n      advertise: true\n      policy: open\n      share_local_candidates: false\n      advert_relays: [\"wss://relay.primal.net\", \"wss://relay.btcforplebs.com\"]\n      dm_relays: [\"wss://relay.primal.net\", \"wss://relay.btcforplebs.com\"]\ndns:\n  enabled: false\ntransports:\n  udp:\n    bind_addr: \"0.0.0.0:0\"\n    advertise_on_nostr: true\n    public: false\npeers: []\n".to_string()
    };
    let (tx, rx) = channel::<Vec<u8>>();
    let node = FipsNode::start(&generate_nsec(), &yaml, Box::new(move |p: &[u8]| {
        let _ = tx.send(p.to_vec());
    }))
    .expect("start");
    println!("npub {}", node.npub());
    println!("address {}", node.address());
    let mut next = Instant::now();
    loop {
        if Instant::now() >= next {
            next = Instant::now() + Duration::from_secs(10);
            match node.control("show_peers", serde_json::Value::Null, Duration::from_secs(2)) {
                Ok(v) => {
                    let peers: Vec<String> = v["peers"].as_array().into_iter().flatten()
                        .filter_map(|p| p["npub"].as_str().map(str::to_owned)).collect();
                    println!("peers {} {:?}", peers.len(), peers);
                }
                Err(e) => println!("peers ? {e:#}"),
            }
        }
        match rx.recv_timeout(Duration::from_millis(500)) {
            Ok(packet) => {
                if let Some(reply) = echo_reply(&packet) {
                    let _ = node.send_packet(&reply);
                    println!("ping answered from {}", std::net::Ipv6Addr::from(<[u8; 16]>::try_from(&packet[8..24]).unwrap()));
                }
            }
            Err(RecvTimeoutError::Timeout) => {}
            Err(RecvTimeoutError::Disconnected) => break,
        }
    }
}
