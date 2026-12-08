import Foundation

/// App -> tunnel: `{"nearby": {"set": true|false}}`, or `{"nearby": {}}`
/// to read. Its own top-level key, so the tunnel's TunnelRequest never
/// mistakes it (and NearbyService.handle never takes a TunnelRequest).
public struct NearbyRequest: Codable, Equatable {
    public struct Body: Codable, Equatable {
        public var set: Bool?
        public init(set: Bool? = nil) { self.set = set }
    }
    public var nearby: Body
    public init(set: Bool? = nil) { nearby = Body(set: set) }

    public func encoded() -> Data { (try? JSONEncoder().encode(self)) ?? Data() }

    static func decode(_ data: Data) -> NearbyRequest? {
        guard let o = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              o.keys.count == 1, o["nearby"] != nil else { return nil }
        return try? JSONDecoder().decode(NearbyRequest.self, from: data)
    }
}

/// Tunnel -> app.
public struct NearbyReply: Codable, Equatable, Sendable {
    public var enabled: Bool
    public var state: NearbyState
    public var peers: [NearbyPeer]

    /// Always under the switch (Logen's line).
    public static let caption = "Nearby devices can see this device is here."

    /// What it is doing, under the caption; nil while off.
    public var statusLine: String? {
        guard enabled else { return nil }
        switch state {
        case .off, .waitingForNode: return "Turn the node on to look for phones."
        case .looking:
            if peers.isEmpty { return "Looking for phones nearby…" }
            let linked = peers.filter(\.linked).count
            let seen = peers.count == 1 ? "1 phone nearby" : "\(peers.count) phones nearby"
            return linked == 0 ? "\(seen), linking…" : "\(seen), \(linked) linked"
        }
    }
}
