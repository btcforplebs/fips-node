import Foundation
import FipsNode
import FipsNodeSettings

/// The node YAML, kept in the app's defaults and handed to the tunnel in the
/// VPN profile. First run writes the defaults below.
enum NodeConfig {
    static let defaultsKey = "fipsNode.yaml"
    static let versionKey = "fipsNode.configVersion"
    /// 2: Logen's B (08ebd49c), nothing advertised. Version 1 starters were
    /// written by the app before any run and never edited, so they are replaced.
    /// 3: `.fips` names on (dns.enabled: true).
    /// 4: zero setup (Tod 12-09): a fresh install dials the droplet. Only a
    /// fresh install gets it; any saved config keeps its peers.
    /// 5: also two of join.fips.network's recommended nodes, picked by npub
    /// hash and dialed via their Nostr adverts (PublicBootstrap, Tod 12-10,
    /// like fips-android). Needs the node's npub, so a run without one (the
    /// Keychain locked on first launch) writes v4 and upgrades next time. An
    /// unedited v4 starter upgrades; an edited config is never touched.
    static let version = 5

    /// `npub` is the node's mesh npub, or nil when the key can't be read.
    static func loadOrCreate(_ d: UserDefaults = .standard, npub: String?) -> String {
        let saved = d.string(forKey: defaultsKey) ?? ""
        let v = d.integer(forKey: versionKey)
        guard !saved.isEmpty else {
            let fresh = npub.map(starter(npub:)) ?? starterYAML
            save(fresh, d)
            d.set(npub == nil ? 4 : version, forKey: versionKey)
            return fresh
        }
        if v == 4, saved == starterYAML {
            // The unedited droplet-only starter: add the public nodes once
            // the npub is known, else wait as v4.
            guard let npub else { return saved }
            let next = starter(npub: npub)
            save(next, d)
            d.set(version, forKey: versionKey)
            return next
        }
        if v >= 3 || (v == 2 && saved != starterYAMLv2) {
            // v3, or edited by the user: keep it as is, peers included.
            if v < version { d.set(version, forKey: versionKey) }
            return saved
        }
        // An unedited v1/v2 starter: dns on as v3 did, still no peers added.
        save(starterYAMLv3, d)
        d.set(version, forKey: versionKey)
        return starterYAMLv3
    }

    static func save(_ yaml: String, _ d: UserDefaults = .standard) { d.set(yaml, forKey: defaultsKey) }

    /// The v5 starter for the node with `npub`: v4 (the droplet) plus its two
    /// PublicBootstrap picks, dialed `via_nostr`, and offchain.pub as an
    /// advert relay because that is where their adverts are. Still nothing
    /// advertised and configured_only: the picks are configured peers.
    static func starter(npub: String) -> String {
        let relays = #"advert_relays: ["wss://relay.primal.net", "wss://relay.btcforplebs.com"]"#
        let withOffchain = #"advert_relays: ["wss://relay.primal.net", "wss://relay.btcforplebs.com", ""# + PublicBootstrap.advertRelay + #""]"#
        precondition(starterYAML.contains(relays))
        return starterYAML.replacingOccurrences(of: relays, with: withOffchain) + PublicBootstrap.peersYAML(ownNpub: npub)
    }

    /// Leaf-only; UDP on port 0 (a fresh random port each start); Nostr
    /// rendezvous on primal + btcforplebs that only answers peers added under
    /// Advanced, with nothing advertised, so the phone's IP never goes out on
    /// relays (Logen 08ebd49c). Same as Tom's Android A3. ConfigRules keeps it so.
    /// The v4 starter, and v5's base. One peer: the droplet (`PublicNodes.middle`), dialed directly over UDP
    /// (`via_nostr: false`), so the phone reaches the mesh with no setup and
    /// still only dials out.
    static let starterYAML = """
        node:
          leaf_only: true
          rendezvous:
            nostr:
              enabled: true
              advertise: false
              policy: configured_only
              share_local_candidates: false
              advert_relays: ["wss://relay.primal.net", "wss://relay.btcforplebs.com"]
              dm_relays: ["wss://relay.primal.net", "wss://relay.btcforplebs.com"]
        dns:
          enabled: true
        transports:
          udp:
            bind_addr: "0.0.0.0:0"
            advertise_on_nostr: false
            public: false
        peers:
          - npub: "npub1emh5ltshpq4fc304pm8gl7pxtfmpqqgz2xcm8kqm4mxwlde7zupqgrma73"
            alias: "FIPS Public (btcforplebs)"
            addresses:
              - transport: udp
                addr: "162.243.8.222:2121"
            connect_policy: auto_connect
            via_nostr: false

        """

    /// The v3 starter (no peers). Unedited v1/v2 starters move to this, not to
    /// v4, so no existing install gains a peer.
    static let starterYAMLv3 = """
        node:
          leaf_only: true
          rendezvous:
            nostr:
              enabled: true
              advertise: false
              policy: configured_only
              share_local_candidates: false
              advert_relays: ["wss://relay.primal.net", "wss://relay.btcforplebs.com"]
              dm_relays: ["wss://relay.primal.net", "wss://relay.btcforplebs.com"]
        dns:
          enabled: true
        transports:
          udp:
            bind_addr: "0.0.0.0:0"
            advertise_on_nostr: false
            public: false
        peers: []

        """

    /// The v2 starter (dns off), replaced by v3 when never edited.
    static let starterYAMLv2 = """
        node:
          leaf_only: true
          rendezvous:
            nostr:
              enabled: true
              advertise: false
              policy: configured_only
              share_local_candidates: false
              advert_relays: ["wss://relay.primal.net", "wss://relay.btcforplebs.com"]
              dm_relays: ["wss://relay.primal.net", "wss://relay.btcforplebs.com"]
        dns:
          enabled: false
        transports:
          udp:
            bind_addr: "0.0.0.0:0"
            advertise_on_nostr: false
            public: false
        peers: []

        """
}

/// The settings screen's check, done by the engine itself
/// (FipsNodeValidateConfig, the same checks as start), after the schema check.
struct EngineValidator: ConfigValidator {
    func validate(yaml: String) async -> ValidationReport {
        var report = await LocalValidator().validate(yaml: yaml)
        if let rule = ConfigRules.problem(yaml) { report.issues.append(.init(.error, rule)) }
        guard report.canSave else { return report }
        var err: UnsafeMutablePointer<CChar>?
        if FipsNodeValidateConfig(yaml, &err) != 0 {
            let msg = err.map { String(cString: $0) } ?? "The node would not accept this config."
            report.issues.append(.init(.error, msg))
        }
        FipsNodeFreeString(err)
        return report
    }
}
