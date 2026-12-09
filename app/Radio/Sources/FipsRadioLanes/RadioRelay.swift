import Foundation
import Darwin

/// One radio peer's socket `[::1]:<port>` (port in the bridge range). The
/// node has the peer at this address: what the engine sends here goes to
/// `onFromEngine` (then over the radio), and `toEngine` hands radio packets
/// to the engine's radio instance. Only [::1] is ever bound or sent to.
///
/// The engine's port comes from `hello` and is re-learned from the source of
/// every engine datagram, so a node restart on a new port heals by itself.
/// That filter only drops strays; Noise is the check on what crosses.
public final class RadioRelay: @unchecked Sendable {
    public let port: UInt16
    public var onFromEngine: ((Data) -> Void)?

    private let fd: Int32
    private let queue: DispatchQueue
    private var source: DispatchSourceRead?
    private let lock = NSLock()
    private var enginePort: UInt16?
    private var closed = false
    private var held: [Data] = []
    public private(set) var toEngineCount = 0
    public private(set) var fromEngineCount = 0

    /// Packets held while the engine's port is unknown (dropped beyond this).
    static let maxHeld = 8

    /// Binds a free port in `ports`. Nil when none is free.
    public init?(enginePort: UInt16?, ports: ClosedRange<UInt16> = NodeBridgeWire.relayPorts,
                 queue: DispatchQueue = DispatchQueue(label: "fipsradio.relay")) {
        let fd = socket(AF_INET6, SOCK_DGRAM, IPPROTO_UDP)
        guard fd >= 0 else { return nil }
        var chosen: UInt16?
        for p in Self.candidates(ports) {
            var a = Loopback.v6(port: p)
            let rc = withUnsafePointer(to: &a) { $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                bind(fd, $0, socklen_t(MemoryLayout<sockaddr_in6>.size))
            } }
            if rc == 0 { chosen = p; break }
        }
        guard let chosen else { Darwin.close(fd); return nil }
        _ = fcntl(fd, F_SETFL, fcntl(fd, F_GETFL) | O_NONBLOCK)
        self.fd = fd
        self.port = chosen
        self.queue = queue
        self.enginePort = enginePort
        let src = DispatchSource.makeReadSource(fileDescriptor: fd, queue: queue)
        src.setEventHandler { [weak self] in self?.drain() }
        src.setCancelHandler { Darwin.close(fd) }
        src.resume()
        source = src
    }

    /// A shuffled walk of the range, at most 64 tries.
    static func candidates(_ r: ClosedRange<UInt16>) -> [UInt16] {
        Array(Array(r).shuffled().prefix(64))
    }

    public func toEngine(_ packet: Data) {
        lock.lock()
        guard !closed else { lock.unlock(); return }
        guard let ep = enginePort else {
            if held.count < Self.maxHeld { held.append(packet) }
            lock.unlock(); return
        }
        toEngineCount += 1
        lock.unlock()
        sendTo(ep, packet)
    }

    public func setEnginePort(_ p: UInt16) {
        lock.lock()
        enginePort = p
        let h = held; held = []
        lock.unlock()
        h.forEach { sendTo(p, $0) }
    }

    public func close() {
        lock.lock()
        guard !closed else { lock.unlock(); return }
        closed = true
        lock.unlock()
        source?.cancel()
        source = nil
    }

    private func sendTo(_ p: UInt16, _ d: Data) {
        var to = Loopback.v6(port: p)
        _ = d.withUnsafeBytes { b in
            withUnsafePointer(to: &to) { $0.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                sendto(fd, b.baseAddress, d.count, 0, $0, socklen_t(MemoryLayout<sockaddr_in6>.size))
            } }
        }
    }

    private func drain() {
        var buf = [UInt8](repeating: 0, count: 2048)
        while true {
            var from = sockaddr_in6()
            var len = socklen_t(MemoryLayout<sockaddr_in6>.size)
            let n = withUnsafeMutablePointer(to: &from) { p in
                p.withMemoryRebound(to: sockaddr.self, capacity: 1) { recvfrom(fd, &buf, buf.count, 0, $0, &len) }
            }
            guard n > 0 else { return }
            guard from.sin6_family == sa_family_t(AF_INET6), Loopback.isV6Loopback(from) else { continue }
            let src = UInt16(bigEndian: from.sin6_port)
            lock.lock()
            let changed = enginePort != src
            if changed { enginePort = src }
            let h = changed ? held : []
            if changed { held = [] }
            fromEngineCount += 1
            lock.unlock()
            h.forEach { sendTo(src, $0) }
            onFromEngine?(Data(buf[0..<n]))
        }
    }
}
