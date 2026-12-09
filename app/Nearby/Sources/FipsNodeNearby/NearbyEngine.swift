import Foundation

/// What NearbyCore needs from the mesh node. The live one is the fipsnode
/// lib in the packet tunnel (FipsNodeEngine); NearbyCore never starts or
/// stops the node, it only follows it.
protocol NearbyEngine: AnyObject {
    /// Running, its MESH npub (never an account key), and its direct peers.
    func status() -> NearbyEngineStatus
    /// The node's bound UDP port (`show_transports`). Blocks up to 2 s.
    func udpPort() -> UInt16?
    /// Dial `npub` at a loopback relay `127.0.0.1:<port>` (AWDL). 0, or a
    /// negative code. Blocks up to 10 s.
    func connect(npub: String, address: String) -> Int32
    /// Dial `npub` at a private or link-local IPv4 on a hotspot / shared
    /// Wi-Fi. 0, or a negative code. Blocks up to 10 s.
    func connectLocal(npub: String, address: String) -> Int32
    /// Dial `npub` at a bridge app's relay `127.0.0.1:<42100-42899>`
    /// (BridgeControl). 0, or a negative code. Blocks up to 10 s.
    func connectBridge(npub: String, address: String) -> Int32
    /// The running node's MESH npub from its status JSON only. Never blocks.
    func ownNpub() -> String?
}

struct NearbyEngineStatus: Equatable {
    var running: Bool
    var npub: String?
    var peers: [String]?
    /// Seconds since the node started; a drop means it restarted.
    var uptime_s: UInt64?

    static let stopped = NearbyEngineStatus(running: false, npub: nil, peers: nil, uptime_s: nil)
}

/// The fipsnode C ABI as closures, so this package builds and tests with no
/// Rust build. The tunnel fills it in (see the README hook):
///
///     NearbyNode(
///         statusJSON: { FipsNodeStatusJSON().map { p in defer { FipsNodeFreeString(p) }; return Data(String(cString: p).utf8) } },
///         control: { cmd, params, ms in var out: UnsafeMutablePointer<CChar>?; let rc = FipsNodeControl(cmd, params, ms, &out); defer { FipsNodeFreeString(out) }; return (rc, out.map { String(cString: $0) } ?? "") })
public struct NearbyNode {
    /// FipsNodeStatusJSON's text. Never blocks.
    public var statusJSON: () -> Data?
    /// FipsNodeControl: (command, params JSON or nil, timeout ms) -> (rc, text).
    public var control: (String, String?, UInt32) -> (rc: Int32, text: String)

    public init(statusJSON: @escaping () -> Data?, control: @escaping (String, String?, UInt32) -> (rc: Int32, text: String)) {
        self.statusJSON = statusJSON
        self.control = control
    }
}

/// NearbyEngine over the fipsnode lib: upstream's `connect` control command
/// (`{npub, address, transport: "udp"}`) is the nvfips connect /
/// connect_local pair, so no Rust patch. The address rules nvfips kept in
/// Rust live here, before anything reaches the node: the AWDL relay only
/// ever hands it loopback, the hotspot lane only private / link-local IPv4.
final class FipsNodeEngine: NearbyEngine {
    static let errBadAddress: Int32 = -1
    static let errBadNpub: Int32 = -1

    private let node: NearbyNode
    init(node: NearbyNode) { self.node = node }

    func status() -> NearbyEngineStatus {
        guard let data = node.statusJSON(), var st = Self.parseStatus(data), st.running else { return .stopped }
        let (rc, text) = node.control("show_peers", nil, 2000)
        st.peers = rc == 0 ? Self.parsePeers(Data(text.utf8)) : []
        return st
    }

    func udpPort() -> UInt16? {
        let end = Date().addingTimeInterval(2)
        while true {
            let (rc, text) = node.control("show_transports", nil, 500)
            if rc == 0, let p = Self.parseUDPPort(Data(text.utf8)) { return p }
            if Date() >= end { return nil }
            Thread.sleep(forTimeInterval: 0.1)
        }
    }

    func connect(npub: String, address: String) -> Int32 {
        guard Self.isLoopbackRelay(address) else { return Self.errBadAddress }
        return dial(npub: npub, address: address)
    }

    func connectLocal(npub: String, address: String) -> Int32 {
        guard Self.isNearbyV4Address(address) else { return Self.errBadAddress }
        return dial(npub: npub, address: address)
    }

    func ownNpub() -> String? {
        guard let data = node.statusJSON(), let st = Self.parseStatus(data), st.running else { return nil }
        return st.npub
    }

    func connectBridge(npub: String, address: String) -> Int32 {
        guard Self.isBridgeRelay(address) else { return Self.errBadAddress }
        return dial(npub: npub, address: address)
    }

    private func dial(npub: String, address: String) -> Int32 {
        guard NearbyAdvert.isNpub(npub), let params = Self.connectParams(npub: npub, address: address) else { return Self.errBadNpub }
        return node.control("connect", params, 10_000).rc
    }

    // MARK: pure parts (tested)

    static func parseStatus(_ data: Data) -> NearbyEngineStatus? {
        guard let o = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else { return nil }
        let running = o["running"] as? Bool ?? false
        let npub = (o["npub"] as? String).flatMap { NearbyAdvert.isNpub($0) ? $0 : nil }
        let up = (o["uptime_s"] as? NSNumber)?.uint64Value
        return NearbyEngineStatus(running: running && npub != nil, npub: npub, peers: nil, uptime_s: up)
    }

    /// The npubs in a `show_peers` answer, in order, without repeats.
    static func parsePeers(_ data: Data) -> [String] {
        guard let o = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let rows = o["peers"] as? [[String: Any]] else { return [] }
        var out: [String] = []
        for r in rows {
            if let n = r["npub"] as? String, n.hasPrefix("npub1"), !out.contains(n) { out.append(n) }
        }
        return out
    }

    /// The first UDP transport's bound port in a `show_transports` answer.
    static func parseUDPPort(_ data: Data) -> UInt16? {
        guard let o = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let rows = o["transports"] as? [[String: Any]] else { return nil }
        for r in rows where r["type"] as? String == "udp" {
            guard let a = r["local_addr"] as? String, let colon = a.lastIndex(of: ":"),
                  let p = UInt16(a[a.index(after: colon)...]), p != 0 else { continue }
            return p
        }
        return nil
    }

    /// `127.0.0.1:<port>` where the port is one of OUR open relays
    /// (NearbyRelay.openPorts), and nothing else: not any loopback port.
    static func isLoopbackRelay(_ address: String, open: Set<UInt16> = NearbyRelay.openPorts) -> Bool {
        guard address.hasPrefix("127.0.0.1:"), let p = UInt16(address.dropFirst("127.0.0.1:".count)) else { return false }
        return p != 0 && open.contains(p)
    }

    /// `127.0.0.1:<port>` with the port in the bridge range, and nothing else.
    static func isBridgeRelay(_ address: String) -> Bool {
        guard address.hasPrefix("127.0.0.1:"), let p = UInt16(address.dropFirst("127.0.0.1:".count)) else { return false }
        return BridgeControl.relayPorts.contains(p)
    }

    /// `a.b.c.d:port` with a private or link-local IPv4 (NearbyLAN.isNearbyV4)
    /// and a non-zero port. IP literals only: upstream resolves names with
    /// lookup_host, so a name could still land on a public IP. Public,
    /// loopback, 0.0.0.0, multicast, broadcast (a .0 or .255 host) and every
    /// IPv6 form (incl. ::ffff:8.8.8.8) are refused.
    static func isNearbyV4Address(_ address: String) -> Bool {
        let parts = address.split(separator: ":", omittingEmptySubsequences: false)
        guard parts.count == 2, let p = UInt16(parts[1]), p != 0 else { return false }
        let o = parts[0].split(separator: ".", omittingEmptySubsequences: false)
        guard o.count == 4 else { return false }
        var bytes: [UInt8] = []
        for s in o {
            guard !s.isEmpty, s.count <= 3, s.allSatisfy(\.isASCII), let b = UInt8(s), String(b) == s else { return false }
            bytes.append(b)
        }
        guard bytes[3] != 0, bytes[3] != 255 else { return false }
        return NearbyLAN.isNearbyV4(bytes)
    }

    static func connectParams(npub: String, address: String) -> String? {
        let o: [String: String] = ["npub": npub, "address": address, "transport": "udp"]
        guard let d = try? JSONSerialization.data(withJSONObject: o, options: [.sortedKeys]) else { return nil }
        return String(data: d, encoding: .utf8)
    }
}
