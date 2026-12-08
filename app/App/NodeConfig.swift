import Foundation
import FipsNode
import FipsNodeSettings

/// The node YAML, kept in the app's defaults and handed to the tunnel in the
/// VPN profile. First run writes the defaults below.
enum NodeConfig {
    static let defaultsKey = "fipsNode.yaml"

    static func loadOrCreate() -> String {
        if let s = UserDefaults.standard.string(forKey: defaultsKey), !s.isEmpty { return s }
        let s = defaultYAML(port: Int.random(in: 20_000...60_999))
        save(s)
        return s
    }

    static func save(_ yaml: String) { UserDefaults.standard.set(yaml, forKey: defaultsKey) }

    /// Leaf-only, a random UDP port picked once (kept across starts so peers
    /// can find it again), Nostr rendezvous on primal + btcforplebs only.
    /// Same node as Ted's S0 spike, without its test peers.
    static func defaultYAML(port: Int) -> String {
        """
        node:
          leaf_only: true
          rendezvous:
            nostr:
              enabled: true
              advertise: true
              policy: configured_only
              share_local_candidates: true
              advert_relays: ["wss://relay.primal.net", "wss://relay.btcforplebs.com"]
              dm_relays: ["wss://relay.primal.net", "wss://relay.btcforplebs.com"]
        dns:
          enabled: false
        transports:
          udp:
            bind_addr: "0.0.0.0:\(port)"
            advertise_on_nostr: true
            public: false
        peers: []

        """
    }
}

/// The settings screen's check, done by the engine itself
/// (FipsNodeValidateConfig, the same checks as start), after the schema check.
struct EngineValidator: ConfigValidator {
    func validate(yaml: String) async -> ValidationReport {
        var report = await LocalValidator().validate(yaml: yaml)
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
