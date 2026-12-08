//! The app's config rules, enforced in Rust (at save, through
//! `validateConfig`, and again at start), so no YAML can run the node:
//!
//! - on a banned relay (damus, nos.lol), judged on the PARSED relay URLs, so
//!   a YAML escape or a percent-encoded host does not slip past a text check;
//! - with a key inside it;
//! - as anything but leaf-only in the SAVED YAML. Routing for others is the
//!   Advanced switch "Help route for others" (A4, off by default) and only
//!   that: [`for_start`] turns leaf_only off at start when the switch is on,
//!   so no YAML edit can do it behind the switch's back;
//! - with UDP on a fixed port (a fixed open port on a phone is a door anyone
//!   can knock on; port 0 lets the OS pick a fresh one each start).
//!
//! - with anything that would put this phone's address on public relays
//!   (A3, Logen's rule that his home IP is never published): rendezvous
//!   `policy: open` or `advertise: true`, or a UDP transport with
//!   `advertise_on_nostr`, `public` or `external_addr`. Peers are added by
//!   hand under Advanced.
//! - with `node.rendezvous.nostr.share_local_candidates` on: it sends the
//!   phone's LAN addresses, encrypted, through relays to a via_nostr peer,
//!   and no IP goes on a relay (Tron's whole-app review).
//! - with the engine's LAN mDNS advert (`node.rendezvous.lan.enabled`). The
//!   Nearby module is the only LAN advert, behind its own Home switch (off by
//!   default); a second, YAML-driven one would announce the phone with the
//!   switch off.
//! - with the .fips DNS responder on anything but loopback (Tron: on a LAN
//!   address its fixed port is reachable by anyone on the network). The
//!   engine turns DNS on by default, bound to `::1`.
//!
//! Tron's keys review of de016c1: the starter config had these, but a saved
//! YAML could drop them.

/// Relay hosts a config may not name (Logen: never damus or nos.lol).
pub const BANNED_RELAY_HOSTS: [&str; 2] = ["damus.io", "nos.lol"];

/// Why `yaml` may not run, or None. A YAML that does not parse is left to
/// the engine's own error (the caller runs `fipsnode::config::parse` next).
pub fn problem(yaml: &str) -> Option<String> {
    check(yaml, false)
}

/// The YAML the node starts with: `yaml` after [`problem`], with
/// `node.leaf_only` set false when the user turned on "Help route for
/// others". Every other rule is checked again on the result.
pub fn for_start(yaml: &str, help_route: bool) -> Result<String, String> {
    if let Some(p) = problem(yaml) {
        return Err(p);
    }
    if !help_route {
        return Ok(yaml.to_string());
    }
    let mut v: serde_yaml::Value = serde_yaml::from_str(yaml).map_err(|e| format!("node config: {e}"))?;
    let node = v
        .as_mapping_mut()
        .and_then(|m| m.get_mut("node"))
        .and_then(|n| n.as_mapping_mut())
        .ok_or("node config has no node section")?;
    node.insert("leaf_only".into(), false.into());
    let out = serde_yaml::to_string(&v).map_err(|e| format!("node config: {e}"))?;
    if let Some(p) = check(&out, true) {
        return Err(p);
    }
    match fipsnode::config::parse(&out) {
        Ok(c) if !c.node.leaf_only => Ok(out),
        Ok(_) => Err("could not turn on routing for others".into()),
        Err(e) => Err(format!("{e:#}")),
    }
}

/// [`problem`], with leaf-only required unless `routing` (the switch).
fn check(yaml: &str, routing: bool) -> Option<String> {
    let lower = yaml.to_ascii_lowercase();
    if let Some(host) = BANNED_RELAY_HOSTS.iter().find(|h| lower.contains(*h)) {
        return Some(banned(host));
    }
    if has_nsec(&lower) {
        return Some("A key does not belong in the config. The node key is set under Advanced, Node key.".into());
    }
    let Ok(config) = fipsnode::config::parse(yaml) else { return None };
    let nostr = &config.node.rendezvous.nostr;
    for url in nostr.advert_relays.iter().chain(nostr.dm_relays.iter()) {
        let host = relay_host(url);
        if let Some(b) = BANNED_RELAY_HOSTS.iter().find(|b| host == **b || host.ends_with(&format!(".{b}"))) {
            return Some(banned(b));
        }
    }
    if !routing && !config.node.leaf_only {
        return Some("Keep node.leaf_only: true. To route for others, use the switch under Advanced.".into());
    }
    // Nothing may publish this phone's address on relays (A3). The engine's
    // policy enum is not re-exported here, so it is read through Debug; the
    // test below proves the match fires.
    if format!("{:?}", nostr.policy) == "Open" {
        return Some(format!("{PRIVATE} Use policy: configured_only and add peers under Advanced."));
    }
    if nostr.advertise {
        // The engine default is true, so it must be written out as false.
        return Some(format!("{PRIVATE} Set node.rendezvous.nostr.advertise: false."));
    }
    if nostr.share_local_candidates {
        // Sends this phone's LAN addresses, encrypted, to a via_nostr peer
        // through relays: still an IP on a relay. Judged on the parsed value,
        // so a left-out key takes the engine default (false today) and is
        // refused here if that default ever flips.
        return Some(format!("{PRIVATE} Set node.rendezvous.nostr.share_local_candidates: false."));
    }
    if config.node.rendezvous.lan.enabled {
        return Some("Keep node.rendezvous.lan.enabled: false. Use \"Find phones nearby\" on Home instead.".into());
    }
    if config.dns.enabled {
        let host = config.dns.bind_addr().trim_matches(|c| c == '[' || c == ']');
        let loopback = host.eq_ignore_ascii_case("localhost")
            || host.parse::<std::net::IpAddr>().is_ok_and(|ip| ip.is_loopback());
        if !loopback {
            return Some("The .fips DNS may only listen on loopback: set dns.enabled: false, or dns.bind_addr: \"::1\".".into());
        }
    }
    // UDP is the only transport this app runs. Every other kind is refused:
    // tcp listens on a fixed port, and the rest are not built for phones.
    let t = &config.transports;
    for (kind, used) in [
        ("tcp", !t.tcp.is_empty()),
        ("ethernet", !t.ethernet.is_empty()),
        ("tor", !t.tor.is_empty()),
        ("nym", !t.nym.is_empty()),
        ("ble", !t.ble.is_empty()),
    ] {
        if used {
            return Some(format!("This app only uses UDP. Remove transports.{kind} from the config."));
        }
    }
    for (name, udp) in config.transports.udp.iter() {
        let label = name.map_or("transports.udp".to_string(), |n| format!("transports.udp.{n}"));
        if udp.advertise_on_nostr == Some(true) || udp.public == Some(true) || udp.external_addr.is_some() {
            return Some(format!("{PRIVATE} Remove advertise_on_nostr, public and external_addr from {label}."));
        }
        let Some(bind) = udp.bind_addr.as_deref() else {
            return Some(format!("{label} needs bind_addr with port 0 (the default is the fixed port 2121)."));
        };
        let port = bind.rsplit_once(':').and_then(|(_, p)| p.parse::<u16>().ok());
        if port != Some(0) {
            return Some(format!("{label}: use port 0 (bind_addr \"0.0.0.0:0\"). A fixed port is an open door on a phone."));
        }
    }
    None
}

/// `a.b.c.d:port` with a private (10/8, 172.16/12, 192.168/16) or
/// link-local (169.254/16) IPv4 and a non-zero port: the only addresses
/// `connectLocal` dials. Never public, loopback, CGNAT, IPv6 or a host name.
/// Same rule as the Nearby module's Kotlin `NearbyAddress.isNearby`.
pub fn nearby_v4(address: &str) -> bool {
    match address.parse::<std::net::SocketAddrV4>() {
        Ok(a) => a.port() != 0 && (a.ip().is_private() || a.ip().is_link_local()),
        Err(_) => false,
    }
}

const PRIVATE: &str = "This app never posts the phone's address on relays.";

fn banned(host: &str) -> String {
    format!("This app does not use {host}. Remove it from the config.")
}

fn has_nsec(lower: &str) -> bool {
    let bytes = lower.as_bytes();
    let mut i = 0;
    while let Some(at) = lower[i..].find("nsec1") {
        let start = i + at + 5;
        if bytes[start..].iter().take_while(|b| b.is_ascii_alphanumeric()).count() >= 20 {
            return true;
        }
        i = start;
    }
    false
}

/// The host of a relay URL, lowercased, with percent-escapes decoded.
fn relay_host(url: &str) -> String {
    let rest = url.split_once("://").map_or(url, |(_, r)| r);
    let host = rest.split(['/', '?', '#']).next().unwrap_or("");
    let host = host.rsplit_once('@').map_or(host, |(_, h)| h);
    let host = host.split(':').next().unwrap_or("");
    let mut out = Vec::new();
    let b = host.as_bytes();
    let mut i = 0;
    while i < b.len() {
        if b[i] == b'%' && i + 2 < b.len() {
            if let Ok(v) = u8::from_str_radix(&host[i + 1..i + 3], 16) {
                out.push(v);
                i += 3;
                continue;
            }
        }
        out.push(b[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).to_ascii_lowercase().trim_end_matches('.').to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A config that passes every rule; each test breaks one thing.
    const OK: &str = "node:\n  leaf_only: true\n  rendezvous:\n    nostr:\n      advertise: false\n      advert_relays: [\"wss://relay.primal.net\"]\n      dm_relays: [\"wss://relay.btcforplebs.com\"]\ntransports:\n  udp:\n    bind_addr: \"0.0.0.0:0\"\n";

    #[test]
    fn the_good_config_passes() {
        assert_eq!(problem(OK), None);
    }

    #[test]
    fn banned_relays_any_case() {
        for r in ["wss://relay.damus.io", "wss://nos.lol", "WSS://NOS.LOL/", "wss://Relay.Damus.IO"] {
            assert!(problem(&OK.replace("wss://relay.primal.net", r)).is_some(), "{r}");
        }
    }

    #[test]
    fn banned_relays_hidden_by_escapes_are_caught_on_the_parsed_url() {
        // YAML double-quoted escape: the raw text has no "nos.lol".
        let escaped = OK.replace("wss://relay.primal.net", "wss://nos\\x2elol");
        assert!(!escaped.contains("nos.lol"));
        assert!(problem(&escaped).is_some(), "YAML escape slipped past");
        // Percent-encoded dot.
        let pct = OK.replace("wss://relay.primal.net", "wss://relay.damus%2Eio/");
        assert!(problem(&pct).is_some(), "percent-encoding slipped past");
        // Not banned: a host that merely contains the letters elsewhere.
        assert_eq!(relay_host("wss://user@Relay.Primal.NET:443/path"), "relay.primal.net");
    }

    #[test]
    fn a_key_anywhere_is_refused() {
        let nsec = "nsec1vl029mgpspedva04g90vltkh6fvh240zqtv9k0t9af8935ke9laqsnlfe5";
        assert!(problem(&format!("{OK}# {nsec}\n")).is_some());
        assert!(problem(&format!("# {}\n{OK}", nsec.to_uppercase())).is_some());
        assert_eq!(problem(&format!("# nsec1 keys go under Advanced\n{OK}")), None);
    }

    #[test]
    fn engine_lan_advert_is_refused() {
        let on = OK.replace("  rendezvous:\n", "  rendezvous:\n    lan:\n      enabled: true\n");
        assert!(problem(&on).unwrap().contains("rendezvous.lan"), "{:?}", problem(&on));
        let off = OK.replace("  rendezvous:\n", "  rendezvous:\n    lan:\n      enabled: false\n");
        assert_eq!(problem(&off), None);
    }

    #[test]
    fn nearby_v4_only_local_link() {
        for ok in ["192.168.49.1:4000", "192.168.43.7:1", "172.20.10.2:65535", "10.0.0.5:2121", "172.31.255.1:9", "169.254.3.4:80"] {
            assert!(nearby_v4(ok), "{ok}");
        }
        for no in [
            "8.8.8.8:53", "1.1.1.1:2121", "127.0.0.1:2121", "100.64.0.1:2121", "172.32.0.1:2121", "0.0.0.0:2121",
            "192.168.1.1:0", "192.168.1.1", "[fe80::1]:2121", "[::ffff:192.168.1.1]:2121", "fd00::1", "localhost:2121",
            "router.local:2121", "192.168.001.1:2121", "192.168.1.1:99999", " 192.168.1.1:2121", "",
        ] {
            assert!(!nearby_v4(no), "{no}");
        }
    }

    #[test]
    fn leaf_only_is_required() {
        assert!(problem(&OK.replace("  leaf_only: true\n", "  leaf_only: false\n")).unwrap().contains("leaf_only: true"));
        assert!(problem(&OK.replace("  leaf_only: true\n", "")).unwrap().contains("leaf_only: true"), "absent = upstream default false");
    }

    #[test]
    fn only_udp_transports_are_allowed() {
        // Tron's probe: a fixed-port tcp listener passed the udp-only checks.
        let tcp = format!("{OK}  tcp:\n    bind_addr: \"0.0.0.0:2121\"\n");
        assert!(problem(&tcp).unwrap().contains("transports.tcp"), "{:?}", problem(&tcp));
        let tcp_no_bind = format!("{OK}  tcp:\n    mtu: 1400\n");
        assert!(problem(&tcp_no_bind).unwrap().contains("transports.tcp"), "{:?}", problem(&tcp_no_bind));
        let tor = format!("{OK}  tor:\n    mode: socks5\n");
        if fipsnode::config::parse(&tor).is_ok() {
            assert!(problem(&tor).unwrap().contains("transports.tor"), "{:?}", problem(&tor));
        }
        assert_eq!(problem(OK), None);
    }

    #[test]
    fn nothing_may_advertise_the_phones_address() {
        let open = OK.replace("    nostr:\n", "    nostr:\n      enabled: true\n      policy: open\n");
        assert!(problem(&open).unwrap().contains("configured_only"), "{:?}", problem(&open));
        let configured = OK.replace("    nostr:\n", "    nostr:\n      enabled: true\n      policy: configured_only\n");
        assert_eq!(problem(&configured), None);
        let adv = OK.replace("advertise: false", "advertise: true");
        // The engine default is true, so leaving it out is refused too.
        let unsaid = OK.replace("      advertise: false\n", "");
        assert!(problem(&unsaid).unwrap().contains("advertise: false"), "{:?}", problem(&unsaid));
        assert!(problem(&adv).unwrap().contains("advertise: false"), "{:?}", problem(&adv));
        for extra in ["advertise_on_nostr: true", "public: true", "external_addr: \"198.51.100.1\""] {
            // Nostr on, or the engine itself refuses advertise_on_nostr (and
            // this rule would never be reached).
            let y = format!("{OK}    {extra}\n").replace("    nostr:\n", "    nostr:\n      enabled: true\n");
            assert!(fipsnode::config::parse(&y).is_ok(), "{extra}: the engine refuses it, so this proves nothing");
            assert!(problem(&y).unwrap().contains("never posts"), "{extra}: {:?}", problem(&y));
        }
        // Saying no out loud is fine.
        assert_eq!(problem(&format!("{OK}    advertise_on_nostr: false\n    public: false\n")), None);
    }

    #[test]
    fn lan_candidates_never_go_through_relays() {
        let on = OK.replace("      advertise: false\n", "      advertise: false\n      share_local_candidates: true\n");
        assert!(problem(&on).unwrap().contains("share_local_candidates: false"), "{:?}", problem(&on));
        // Left out: the engine default must stay off, or this config would
        // share them; the check reads the parsed value, so it refuses then.
        let c = fipsnode::config::parse(OK).unwrap();
        assert!(!c.node.rendezvous.nostr.share_local_candidates);
        assert_eq!(problem(OK), None);
        let off = OK.replace("      advertise: false\n", "      advertise: false\n      share_local_candidates: false\n");
        assert_eq!(problem(&off), None);
        // Help-route start path checks it too.
        assert!(for_start(&on, true).unwrap_err().contains("share_local_candidates"));
    }

    #[test]
    fn dns_only_on_loopback() {
        for bind in ["\"::\"", "\"0.0.0.0\"", "\"192.168.1.5\""] {
            let y = format!("{OK}dns:\n  enabled: true\n  bind_addr: {bind}\n  port: 5354\n");
            assert!(problem(&y).unwrap().contains("loopback"), "{bind}: {:?}", problem(&y));
        }
        for bind in ["\"::1\"", "\"127.0.0.1\"", "localhost"] {
            assert_eq!(problem(&format!("{OK}dns:\n  enabled: true\n  bind_addr: {bind}\n")), None, "{bind}");
        }
        assert_eq!(problem(&format!("{OK}dns:\n  enabled: false\n  bind_addr: \"::\"\n")), None);
        assert_eq!(problem(OK), None, "engine default is ::1");
    }

    #[test]
    fn routing_for_others_only_through_the_switch() {
        // Switch off: the saved YAML runs as written, leaf-only.
        let off = for_start(OK, false).unwrap();
        assert!(fipsnode::config::parse(&off).unwrap().node.leaf_only);
        // Switch on: leaf_only goes false, and the rest of the config stays.
        let on = for_start(OK, true).unwrap();
        let c = fipsnode::config::parse(&on).unwrap();
        assert!(!c.node.leaf_only, "{on}");
        assert!(!c.node.rendezvous.nostr.advertise);
        assert_eq!(c.transports.udp.iter().next().unwrap().1.bind_addr.as_deref(), Some("0.0.0.0:0"));
        // A YAML edit cannot do it without the switch, with or without it on.
        let edited = OK.replace("leaf_only: true", "leaf_only: false");
        assert!(for_start(&edited, false).unwrap_err().contains("switch"));
        assert!(for_start(&edited, true).unwrap_err().contains("switch"));
        // The switch does not open anything else: the other rules still hold.
        let open = OK.replace("advertise: false", "advertise: true");
        assert!(for_start(&open, true).unwrap_err().contains("never posts"));
    }

    #[test]
    fn udp_must_use_port_zero() {
        assert!(problem(&OK.replace("0.0.0.0:0", "0.0.0.0:2121")).unwrap().contains("port 0"));
        assert!(problem(&OK.replace("    bind_addr: \"0.0.0.0:0\"\n", "    mtu: 1280\n")).unwrap().contains("bind_addr"), "absent = fixed 2121");
        assert_eq!(problem(&OK.replace("0.0.0.0:0", "[::]:0")), None);
        let named = OK.replace("  udp:\n    bind_addr: \"0.0.0.0:0\"\n", "  udp:\n    a:\n      bind_addr: \"0.0.0.0:0\"\n    b:\n      bind_addr: \"0.0.0.0:9999\"\n");
        assert!(problem(&named).unwrap().contains("transports.udp.b"), "{:?}", problem(&named));
    }
}
