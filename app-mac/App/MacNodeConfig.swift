import Foundation
import FipsNode
import FipsNodeSettings

/// The node YAML, kept in the app's defaults and handed to the tunnel in the
/// VPN profile. First run writes the starter below.
enum MacNodeConfig {
    static let defaultsKey = "fipsNodeMac.yaml"

    static func loadOrCreate(_ d: UserDefaults = .standard) -> String {
        if let s = d.string(forKey: defaultsKey), !s.isEmpty {
            let next = MacDNSUpgrade.apply(s, d)
            if next != s { d.set(next, forKey: defaultsKey) }
            return next
        }
        let s = starterYAML(port: Int.random(in: 20000...60999))
        d.set(s, forKey: defaultsKey)
        d.set(MacDNSUpgrade.version, forKey: MacDNSUpgrade.versionKey)
        return s
    }

    static func save(_ yaml: String) { UserDefaults.standard.set(yaml, forKey: defaultsKey) }

    /// A full node (not leaf-only) on one fixed UDP port, picked once, with
    /// Nostr off: nothing about this Mac goes to relays (Logen's B). Peers
    /// dial it on the LAN from its QR; it accepts any peer that dials in.
    /// `.fips` names are on: answered inside the tunnel, never sent out.
    static func starterYAML(port: Int) -> String {
        """
        node:
          rendezvous:
            nostr:
              enabled: false
              advertise: false
              policy: configured_only
              share_local_candidates: false
              advert_relays: ["wss://relay.primal.net", "wss://relay.btcforplebs.com"]
              dm_relays: ["wss://relay.primal.net", "wss://relay.btcforplebs.com"]
        dns:
          enabled: true
        transports:
          udp:
            bind_addr: "0.0.0.0:\(port)"
            advertise_on_nostr: false
            public: false
        peers: []

        """
    }
}

/// Settings' check: schema, the Mac rules, then the engine itself.
struct MacEngineValidator: ConfigValidator {
    func validate(yaml: String) async -> ValidationReport {
        var report = await LocalValidator().validate(yaml: yaml)
        if let rule = MacConfigRules.problem(yaml) { report.issues.append(.init(.error, rule)) }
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
