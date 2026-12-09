import Foundation
import Darwin

/// The bridge port: lets an app that carries the radio hop for the node
/// (an event app open on screen, using Multipeer) hook into it with no
/// pasting. A UDP socket on 127.0.0.1:4240 inside the tunnel, loopback only.
///
///     app -> {"v":1,"op":"hello"}
///     node <- {"v":1,"op":"node","npub":"<MESH npub>","udp":<engine port>}
///     app -> {"v":1,"op":"dial","npub":"<neighbour npub>","port":<relay port>}
///     node <- {"v":1,"op":"dial","npub":"…","rc":0}
///
/// `dial` makes the engine connect to `npub` at `127.0.0.1:<port>` right
/// away (a runtime peer, never written to the YAML), so the link is up in
/// about a second instead of after a pasted peer link and the engine's
/// backoff. The npub is the node's MESH key, never an account key.
///
/// Any app on the phone can reach 127.0.0.1, so: ports only from the bridge
/// range, at most `maxPeers` distinct neighbours per node run, one dial per
/// npub per `minRedial`, and a global rate cap. Noise still decides who the
/// link is with: a wrong npub never completes a handshake.
public enum BridgeControl {
    public static let port: UInt16 = 4240
    public static let relayPorts: ClosedRange<UInt16> = 42100...42899

    public enum Request: Equatable {
        case hello
        case dial(npub: String, port: UInt16)
    }

    public static func parse(_ d: Data) -> Request? {
        guard d.count <= 512, let o = (try? JSONSerialization.jsonObject(with: d)) as? [String: Any],
              (o["v"] as? NSNumber)?.intValue == 1, let op = o["op"] as? String else { return nil }
        switch op {
        case "hello": return .hello
        case "dial":
            guard let n = o["npub"] as? String, NearbyAdvert.isNpub(n),
                  let p = (o["port"] as? NSNumber)?.intValue, p >= Int(relayPorts.lowerBound), p <= Int(relayPorts.upperBound)
            else { return nil }
            return .dial(npub: n, port: UInt16(p))
        default: return nil
        }
    }

    static func reply(_ o: [String: Any]) -> Data {
        (try? JSONSerialization.data(withJSONObject: o.merging(["v": 1]) { a, _ in a }, options: [.sortedKeys])) ?? Data()
    }

    /// The dial address for a bridge relay, or nil when it isn't one.
    static func relayAddress(_ port: UInt16) -> String? { relayPorts.contains(port) ? "127.0.0.1:\(port)" : nil }
}

/// Who may be dialed now (pure, tested).
public struct BridgeLimiter: Equatable {
    public static let maxPeers = 16
    public static let minRedial: TimeInterval = 2
    public static let perSecond = 20

    public enum Verdict: Equatable { case ok, tooSoon, full, rateLimited, own }

    private(set) var lastDial: [String: Date] = [:]
    private var windowStart = Date.distantPast
    private var inWindow = 0

    public init() {}

    public mutating func check(npub: String, own: String?, now: Date) -> Verdict {
        if npub == own { return .own }
        if now.timeIntervalSince(windowStart) >= 1 { windowStart = now; inWindow = 0 }
        guard inWindow < Self.perSecond else { return .rateLimited }
        inWindow += 1
        if let last = lastDial[npub] {
            guard now.timeIntervalSince(last) >= Self.minRedial else { return .tooSoon }
        } else if lastDial.count >= Self.maxPeers {
            return .full
        }
        lastDial[npub] = now
        return .ok
    }

    /// A node restart forgets its runtime peers: start over.
    public mutating func reset() { self = BridgeLimiter() }
}

/// The socket half, in the tunnel next to the node.
public final class BridgeControlService: @unchecked Sendable {
    private let engine: NearbyEngine
    private let queue = DispatchQueue(label: "fipsnode.bridge")
    private let dialQueue = DispatchQueue(label: "fipsnode.bridge.dial", attributes: .concurrent)
    private var fd: Int32 = -1
    private var source: DispatchSourceRead?
    private var limiter = BridgeLimiter()
    private let port: UInt16

    public convenience init(node: NearbyNode, port: UInt16 = BridgeControl.port) {
        self.init(engine: FipsNodeEngine(node: node), port: port)
    }

    init(engine: NearbyEngine, port: UInt16 = BridgeControl.port) {
        self.engine = engine
        self.port = port
    }

    /// After the node is up. Idempotent.
    public func start() {
        queue.async { [self] in
            guard fd < 0 else { return }
            limiter.reset()
            let s = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP)
            guard s >= 0 else { return }
            var a = NearbyRelay.loopback(port: port)
            let rc = withUnsafePointer(to: &a) { $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { bind(s, $0, socklen_t(MemoryLayout<sockaddr_in>.size)) } }
            guard rc == 0 else { NearbyLog.line("bridge bind 127.0.0.1:\(port) failed errno \(errno)"); close(s); return }
            _ = fcntl(s, F_SETFL, fcntl(s, F_GETFL) | O_NONBLOCK)
            fd = s
            let src = DispatchSource.makeReadSource(fileDescriptor: s, queue: queue)
            src.setEventHandler { [weak self] in self?.drain() }
            src.setCancelHandler { close(s) }
            src.resume()
            source = src
            NearbyLog.line("bridge port 127.0.0.1:\(port) open")
        }
    }

    public func stop() {
        queue.async { [self] in
            source?.cancel(); source = nil; fd = -1
        }
    }

    private func drain() {
        var buf = [UInt8](repeating: 0, count: 600)
        while fd >= 0 {
            var from = sockaddr_in()
            var len = socklen_t(MemoryLayout<sockaddr_in>.size)
            let n = withUnsafeMutablePointer(to: &from) { p in
                p.withMemoryRebound(to: sockaddr.self, capacity: 1) { recvfrom(fd, &buf, buf.count, 0, $0, &len) }
            }
            guard n > 0 else { return }
            guard from.sin_addr.s_addr == inet_addr("127.0.0.1") else { continue }
            guard let req = BridgeControl.parse(Data(buf[0..<n])) else { continue }
            handle(req, from: from)
        }
    }

    private func handle(_ req: BridgeControl.Request, from: sockaddr_in) {
        switch req {
        case .hello:
            // status/udpPort block up to 2 s each: off the socket queue.
            dialQueue.async { [self] in
                let st = engine.status()
                guard st.running, let npub = st.npub else { send(BridgeControl.reply(["op": "node", "running": false]), to: from); return }
                var o: [String: Any] = ["op": "node", "running": true, "npub": npub]
                if let p = engine.udpPort() { o["udp"] = Int(p) }
                send(BridgeControl.reply(o), to: from)
            }
        case let .dial(npub, port):
            let own = engine.status().npub
            let verdict = limiter.check(npub: npub, own: own, now: Date())
            guard verdict == .ok, let address = BridgeControl.relayAddress(port) else {
                send(BridgeControl.reply(["op": "dial", "npub": npub, "rc": -2, "why": "\(verdict)"]), to: from); return
            }
            dialQueue.async { [self] in
                let rc = engine.connectBridge(npub: npub, address: address)
                NearbyLog.line("bridge dial \(npub.prefix(12))… at \(address) rc \(rc)")
                send(BridgeControl.reply(["op": "dial", "npub": npub, "rc": Int(rc)]), to: from)
            }
        }
    }

    private func send(_ d: Data, to: sockaddr_in) {
        queue.async { [self] in
            guard fd >= 0 else { return }
            var to = to
            _ = d.withUnsafeBytes { b in
                withUnsafePointer(to: &to) { $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                    sendto(fd, b.baseAddress, d.count, 0, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
                } }
            }
        }
    }
}
