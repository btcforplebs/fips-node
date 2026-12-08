//! The node YAML the app hands us, checked and adjusted for a packet tunnel.
//!
//! The YAML is the user's (the app's settings screen writes it), so this
//! module changes as little as it can. What it does change, and why:
//!
//! - **No key in the YAML.** The engine reads no key from its config: the
//!   mesh key is passed to `Node::with_identity` on its own. A YAML that
//!   names one (`node.identity.nsec`, removed upstream) is refused, so nobody
//!   pastes a key into the settings and believes the node runs under it.
//! - **Control socket off.** `node.control` binds a unix socket under a
//!   runtime dir or `/tmp`, which a sandboxed extension cannot write, and the
//!   node would fail to start. The app talks to the node through
//!   [`crate::control`] instead, so the socket is forced off.
//! - **No system TUN.** The tunnel owns the TUN; `enable_app_owned_tun`
//!   makes the engine skip creating one whatever `tun.*` says.

use anyhow::{Context, Result};
use fips::Config;

/// Parse, refuse a key, force the control socket off, and validate. Any
/// error is meant for the user (the settings screen shows it).
pub fn parse(yaml: &str) -> Result<Config> {
    let raw: serde_yaml::Value = if yaml.trim().is_empty() {
        serde_yaml::Value::Mapping(Default::default())
    } else {
        serde_yaml::from_str(yaml).context("node config is not valid YAML")?
    };
    anyhow::ensure!(
        raw.is_mapping() || raw.is_null(),
        "node config must be a YAML mapping (node:, transports:, peers: ...)"
    );
    if let Some(identity) = raw.get("node").and_then(|n| n.get("identity")) {
        for key in ["nsec", "key", "secret_key", "key_file"] {
            anyhow::ensure!(
                identity.get(key).is_none(),
                "node.identity.{key} is not read here: the mesh key is set in the app, not in the config"
            );
        }
    }
    let mut config: Config = if raw.is_null() {
        Config::default()
    } else {
        serde_yaml::from_value(raw).context("node config")?
    };
    config.node.control.enabled = false;
    // Parsing alone accepts entries the node later drops (a malformed peer
    // npub, say); validate so the user hears about them now.
    config.validate().context("node config")?;
    Ok(config)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn empty_yaml_is_the_default_node_with_control_off() {
        let c = parse("").unwrap();
        assert!(!c.node.control.enabled);
        assert!(Config::default().node.control.enabled, "the default must be on, or this test proves nothing");
    }

    #[test]
    fn control_socket_is_forced_off_even_when_asked_for() {
        let c = parse("node:\n  control:\n    enabled: true\n").unwrap();
        assert!(!c.node.control.enabled);
    }

    #[test]
    fn a_key_in_the_yaml_is_refused() {
        let e = parse("node:\n  identity:\n    nsec: nsec1abc\n").unwrap_err();
        assert!(format!("{e:#}").contains("node.identity.nsec"), "{e:#}");
    }

    #[test]
    fn identity_persistent_alone_is_fine() {
        parse("node:\n  identity:\n    persistent: false\n").unwrap();
    }

    #[test]
    fn malformed_yaml_is_an_error_not_a_default() {
        assert!(parse("node: [unclosed").is_err());
        assert!(parse("- a\n- list\n").is_err());
    }

    #[test]
    fn user_settings_survive() {
        let c = parse("node:\n  leaf_only: true\ntransports:\n  udp:\n    bind_addr: \"0.0.0.0:2121\"\n").unwrap();
        assert!(c.node.leaf_only);
    }
}
