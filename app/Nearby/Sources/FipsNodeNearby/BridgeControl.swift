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
/// Radio lane (app/Radio, FipsRadioLanes: Bluetooth LE). The hello answer
/// also carries `"radio":<port>`, the node's non-accepting UDP instance
/// (`RadioTransport`, `[::]`, mtu 1400). A dial with `"lane":"radio"` makes the
/// engine dial `[::1]:<port>` from that instance (`udp/radio`), so a radio
/// link never shares the internet socket and the internet never uses it:
///
///     app -> {"v":1,"op":"dial","lane":"radio","npub":"…","port":<relay port>}
///     app -> {"v":1,"op":"linked","npub":"…","port":<relay port>}
///     node <- {"v":1,"op":"linked","npub":"…","port":<relay port>,"up":true}
///
/// `linked` answers whether `npub` is an authenticated peer whose active
/// link runs through `[::1]:<port>`: the lane closes a BLE session the
/// engine never confirms (a fake advertiser can't hold a slot), and never
/// lets a new one evict a confirmed one. Radio dials have their own limiter,
/// so a BLE device cycling keys can't starve AWDL / bridge-app dials.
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
        /// A radio relay on [::1], dialed from the `radio` UDP instance.
        case dialRadio(npub: String, port: UInt16)
        /// Is `npub` an authenticated peer over the radio relay at `port`?
        case linked(npub: String, port: UInt16)
    }

    public static func parse(_ d: Data) -> Request? {
        guard d.count <= 512, let o = (try? JSONSerialization.jsonObject(with: d)) as? [String: Any],
              (o["v"] as? NSNumber)?.intValue == 1, let op = o["op"] as? String else { return nil }
        switch op {
        case "hello": return .hello
        case "dial", "linked":
            guard let n = o["npub"] as? String, NearbyAdvert.isNpub(n),
                  let p = (o["port"] as? NSNumber)?.intValue, p >= Int(relayPorts.lowerBound), p <= Int(relayPorts.upperBound)
            else { return nil }
            if op == "linked" { return o["lane"] == nil ? .linked(npub: n, port: UInt16(p)) : nil }
            switch o["lane"] as? String {
            case nil: return .dial(npub: n, port: UInt16(p))
            case "radio": return .dialRadio(npub: n, port: UInt16(p))
            default: return nil
            }
        default: return nil
        }
    }

    static func reply(_ o: [String: Any]) -> Data {
        (try? JSONSerialization.data(withJSONObject: o.merging(["v": 1]) { a, _ in a }, options: [.sortedKeys])) ?? Data()
    }

    /// The dial address for a bridge relay, or nil when it isn't one.
    static func relayAddress(_ port: UInt16) -> String? { relayPorts.contains(port) ? "127.0.0.1:\(port)" : nil }

    /// The dial address for a radio relay on [::1], or nil when it isn't one.
    static func radioRelayAddress(_ port: UInt16) -> String? { relayPorts.contains(port) ? "[::1]:\(port)" : nil }
}

/// Who may be dialed now (pure, tested).
///
/// A slot is a neighbour dialed in the last `slotTTL` seconds; it frees by
/// itself, so a full table never locks out new phones for the rest of the
/// run (Tron M2). Only accepted dials count toward the per-second cap, so
/// refused junk can't starve real dials.
public struct BridgeLimiter: Equatable {
    public static let maxPeers = 16
    public static let minRedial: TimeInterval = 2
    public static let slotTTL: TimeInterval = 60
    public static let perSecond = 20

    public enum Verdict: Equatable { case ok, tooSoon, full, rateLimited, own }

    private(set) var lastDial: [String: Date] = [:]
    private var windowStart = Date.distantPast
    private var inWindow = 0

    public init() {}

    public mutating func check(npub: String, own: String?, now: Date) -> Verdict {
        if npub == own { return .own }
        lastDial = lastDial.filter { now.timeIntervalSince($0.value) < Self.slotTTL }
        if let last = lastDial[npub], now.timeIntervalSince(last) < Self.minRedial { return .tooSoon }
        if lastDial[npub] == nil, lastDial.count >= Self.maxPeers { return .full }
        if now.timeIntervalSince(windowStart) >= 1 { windowStart = now; inWindow = 0 }
        guard inWindow < Self.perSecond else { return .rateLimited }
        inWindow += 1
        lastDial[npub] = now
        return .ok
    }

    /// A node restart forgets its runtime peers: start over.
    public mutating func reset() { self = BridgeLimiter() }
}

/// The node's answer to `hello`, refreshed at most once a second (Tron M1:
/// a hello must never cost an engine call of its own).
struct NodeInfoCache: Equatable {
    static let maxAge: TimeInterval = 1
    var reply: Data?
    var at = Date.distantPast
    var refreshing = false

    /// Whether a refresh should start now.
    mutating func needsRefresh(now: Date) -> Bool {
        guard !refreshing, now.timeIntervalSince(at) >= Self.maxAge else { return false }
        refreshing = true
        return true
    }

    mutating func store(_ d: Data, now: Date) { reply = d; at = now; refreshing = false }
}

/// The socket half, in the tunnel next to the node.
///
/// Threads: the socket queue only parses, limits and answers from the cache;
/// every engine call (status, transports, connect) runs on ONE serial queue
/// with a bounded backlog, so no burst of packets can pile up blocked threads.
public final class BridgeControlService: @unchecked Sendable {
    static let maxBacklog = 16
    static let maxWaiters = 8

    private let engine: NearbyEngine
    private let queue = DispatchQueue(label: "fipsnode.bridge")
    private let engineQueue = DispatchQueue(label: "fipsnode.bridge.engine")
    private var fd: Int32 = -1
    private var source: DispatchSourceRead?
    private var limiter = BridgeLimiter()
    /// Radio (BLE) dials: their own budget (Tron S2).
    private var radioLimiter = BridgeLimiter()
    private var cache = NodeInfoCache()
    private var waiters: [sockaddr_in] = []
    private var backlog = 0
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
            limiter.reset(); radioLimiter.reset(); cache = NodeInfoCache(); waiters = []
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

    /// On `queue`.
    private func handle(_ req: BridgeControl.Request, from: sockaddr_in) {
        switch req {
        case .hello:
            let now = Date()
            if let r = cache.reply, now.timeIntervalSince(cache.at) < 30 {
                send(r, to: from)            // answer from the cache, even if a refresh is due
            } else if waiters.count < Self.maxWaiters {
                waiters.append(from)         // first hello (or a long-idle node): answer after the refresh
            }
            if cache.needsRefresh(now: now) { refreshInfo() }
        case let .dial(npub, port):
            dial(npub: npub, address: BridgeControl.relayAddress(port), radio: false, from: from)
        case let .dialRadio(npub, port):
            dial(npub: npub, address: BridgeControl.radioRelayAddress(port), radio: true, from: from)
        case let .linked(npub, port):
            guard let address = BridgeControl.radioRelayAddress(port), backlog < Self.maxBacklog else {
                send(BridgeControl.reply(["op": "linked", "npub": npub, "port": Int(port), "up": false, "why": "busy"]), to: from); return
            }
            backlog += 1
            engineQueue.async { [self] in
                let up = engine.radioLinked(npub: npub, address: address)
                queue.async { [self] in
                    backlog -= 1
                    send(BridgeControl.reply(["op": "linked", "npub": npub, "port": Int(port), "up": up]), to: from)
                }
            }
        }
    }

    /// On `queue`.
    private func dial(npub: String, address: String?, radio: Bool, from: sockaddr_in) {
            // Limiter first, engine never: own npub comes from the cache.
            let verdict = radio ? radioLimiter.check(npub: npub, own: cachedOwnNpub, now: Date())
                                : limiter.check(npub: npub, own: cachedOwnNpub, now: Date())
            guard verdict == .ok, let address else {
                send(BridgeControl.reply(["op": "dial", "npub": npub, "rc": -2, "why": "\(verdict)"]), to: from); return
            }
            guard backlog < Self.maxBacklog else {
                send(BridgeControl.reply(["op": "dial", "npub": npub, "rc": -2, "why": "busy"]), to: from); return
            }
            backlog += 1
            engineQueue.async { [self] in
                let rc = radio ? engine.connectRadio(npub: npub, address: address)
                               : engine.connectBridge(npub: npub, address: address)
                NearbyLog.line("bridge dial \(npub.prefix(12))… at \(address) rc \(rc)")
                queue.async { [self] in
                    backlog -= 1
                    send(BridgeControl.reply(["op": "dial", "npub": npub, "rc": Int(rc)]), to: from)
                }
            }
    }

    private var cachedOwnNpub: String?

    /// On `queue`: one refresh at a time, on the engine queue.
    private func refreshInfo() {
        engineQueue.async { [self] in
            let npub = engine.ownNpub()        // statusJSON only: never blocks
            var o: [String: Any] = ["op": "node", "running": npub != nil]
            if let npub {
                o["npub"] = npub
                if let p = engine.udpPort() { o["udp"] = Int(p) }
                if let p = engine.radioPort() { o["radio"] = Int(p) }
            }
            let reply = BridgeControl.reply(o)
            queue.async { [self] in
                cache.store(reply, now: Date())
                cachedOwnNpub = npub
                let w = waiters; waiters = []
                w.forEach { send(reply, to: $0) }
            }
        }
    }

    /// On `queue`.
    private func send(_ d: Data, to: sockaddr_in) {
        guard fd >= 0 else { return }
        var to = to
        _ = d.withUnsafeBytes { b in
            withUnsafePointer(to: &to) { $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                sendto(fd, b.baseAddress, d.count, 0, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
            } }
        }
    }
}
