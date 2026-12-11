import Foundation

/// "DNS override": resolvers on the mesh, picked by npub, that take every DNS
/// lookup on the phone instead of the network's resolvers. Off (empty) by
/// default.
///
/// With any set, the tunnel lists only these servers as its DNS for every
/// domain (`TunnelNetworkSettings`), so a lookup no server answers fails. It is
/// never asked of the network's resolvers while the tunnel is up.
enum DnsOverride {
    /// The app's UserDefaults key, and the providerConfiguration key the
    /// tunnel reads ([String] npubs, in order).
    static let key = "dnsOverride"

    static func saved(_ defaults: UserDefaults = .standard) -> [String] {
        defaults.stringArray(forKey: key) ?? []
    }

    static func save(_ npubs: [String], _ defaults: UserDefaults = .standard) {
        defaults.set(npubs, forKey: key)
    }

    /// The npubs in `text`, in order, once each: split on commas, spaces or
    /// new lines, anything not shaped like an npub left out. The engine
    /// checks each key again (`FipsNodeDnsOverrideServer`).
    static func parse(_ text: String) -> [String] {
        var seen = Set<String>()
        return text.split(whereSeparator: { $0 == "," || $0.isWhitespace })
            .map { String($0).replacingOccurrences(of: "nostr:", with: "") }
            .filter { $0.count == 63 && $0.hasPrefix("npub1") && seen.insert($0).inserted }
    }
}
