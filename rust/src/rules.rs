//! The app's config rules, enforced in Rust (at save, through
//! `validateConfig`, and again at start), so no YAML can run the node:
//!
//! - on a banned relay (damus, nos.lol), judged on the PARSED relay URLs, so
//!   a YAML escape or a percent-encoded host does not slip past a text check;
//! - with a key inside it;
//! - as anything but leaf-only (a phone does not route for strangers);
//! - with UDP on a fixed port (a fixed open port on a phone is a door anyone
//!   can knock on; port 0 lets the OS pick a fresh one each start).
//!
//! Tron's keys review of de016c1: the starter config had these, but a saved
//! YAML could drop them.

/// Relay hosts a config may not name (Logen: never damus or nos.lol).
pub const BANNED_RELAY_HOSTS: [&str; 2] = ["damus.io", "nos.lol"];

/// Why `yaml` may not run, or None. A YAML that does not parse is left to
/// the engine's own error (the caller runs `fipsnode::config::parse` next).
pub fn problem(yaml: &str) -> Option<String> {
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
    if !config.node.leaf_only {
        return Some("This phone node must be leaf-only: keep node.leaf_only: true.".into());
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
    const OK: &str = "node:\n  leaf_only: true\n  rendezvous:\n    nostr:\n      advert_relays: [\"wss://relay.primal.net\"]\n      dm_relays: [\"wss://relay.btcforplebs.com\"]\ntransports:\n  udp:\n    bind_addr: \"0.0.0.0:0\"\n";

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
    fn leaf_only_is_required() {
        assert!(problem(&OK.replace("  leaf_only: true\n", "  leaf_only: false\n")).unwrap().contains("leaf-only"));
        assert!(problem(&OK.replace("  leaf_only: true\n", "")).unwrap().contains("leaf-only"), "absent = upstream default false");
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
    fn udp_must_use_port_zero() {
        assert!(problem(&OK.replace("0.0.0.0:0", "0.0.0.0:2121")).unwrap().contains("port 0"));
        assert!(problem(&OK.replace("    bind_addr: \"0.0.0.0:0\"\n", "    mtu: 1280\n")).unwrap().contains("bind_addr"), "absent = fixed 2121");
        assert_eq!(problem(&OK.replace("0.0.0.0:0", "[::]:0")), None);
        let named = OK.replace("  udp:\n    bind_addr: \"0.0.0.0:0\"\n", "  udp:\n    a:\n      bind_addr: \"0.0.0.0:0\"\n    b:\n      bind_addr: \"0.0.0.0:9999\"\n");
        assert!(problem(&named).unwrap().contains("transports.udp.b"), "{:?}", problem(&named));
    }
}
