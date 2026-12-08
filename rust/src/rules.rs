//! The app's config rules, enforced again in Rust at start, so a YAML that
//! got past the Kotlin save check (an old file, a bug) still cannot run the
//! node on a banned relay or with a key inside it.

/// Relay hosts a config may not name (Logen: never damus or nos.lol).
pub const BANNED_RELAY_HOSTS: [&str; 2] = ["damus.io", "nos.lol"];

/// Why `yaml` may not run, or None.
pub fn problem(yaml: &str) -> Option<String> {
    let lower = yaml.to_ascii_lowercase();
    if let Some(host) = BANNED_RELAY_HOSTS.iter().find(|h| lower.contains(*h)) {
        return Some(format!("This app does not use {host}. Remove it from the config."));
    }
    // An nsec anywhere in the text: a key does not belong in the config.
    let bytes = lower.as_bytes();
    let mut i = 0;
    while let Some(at) = lower[i..].find("nsec1") {
        let start = i + at + 5;
        let run = bytes[start..].iter().take_while(|b| b.is_ascii_alphanumeric()).count();
        if run >= 20 {
            return Some("A key does not belong in the config. The node key is set under Advanced, Node key.".into());
        }
        i = start;
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn banned_relays_any_case() {
        for r in ["wss://relay.damus.io", "wss://nos.lol", "WSS://NOS.LOL/", "wss://Relay.Damus.IO"] {
            assert!(problem(&format!("node:\n  rendezvous:\n    nostr:\n      advert_relays: [\"{r}\"]\n")).is_some(), "{r}");
        }
        assert!(problem("node:\n  rendezvous:\n    nostr:\n      advert_relays: [\"wss://relay.primal.net\"]\n").is_none());
    }

    #[test]
    fn a_key_anywhere_is_refused() {
        let nsec = "nsec1vl029mgpspedva04g90vltkh6fvh240zqtv9k0t9af8935ke9laqsnlfe5";
        assert!(problem(&format!("node:\n  identity:\n    nsec: {nsec}\n")).is_some());
        assert!(problem(&format!("# {}\n", nsec.to_uppercase())).is_some());
        // The word alone, or a short run, is not a key.
        assert!(problem("# nsec1 keys go under Advanced\n").is_none());
    }
}
