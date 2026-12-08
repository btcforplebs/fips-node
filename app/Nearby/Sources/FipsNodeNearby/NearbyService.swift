import Foundation

/// Where Nearby's log lines go. The tunnel points it at its log ring.
public enum NearbyLog {
    nonisolated(unsafe) public static var sink: ((String) -> Void)? = nil
    static func line(_ s: String) { (sink ?? { NSLog("%@", $0) })("[Nearby] " + s) }
}

/// Find phones nearby, inside the packet tunnel, next to the node.
///
/// Lives in the tunnel, not the app, so it runs as long as the node does (the
/// app is suspended off screen; NV's in-app NearbyLink needed both apps open).
/// Off by default; the app's switch sets it over sendProviderMessage
/// (NearbyWire) and the tunnel keeps the choice in its own defaults.
///
/// Advertises on the local link only (Bonjour `_fips._udp`, TXT = mesh npub +
/// v). Nothing is posted on relays and no IP goes in the advert.
public final class NearbyService: @unchecked Sendable {
    public static let enabledKey = "nearby.enabled"

    private let core: NearbyCore
    private let defaults: UserDefaults
    private let q = DispatchQueue(label: "nearby.service")
    private var timer: DispatchSourceTimer?
    private var nodeUp = false
    private let lock = NSLock()
    private var snapshot = NearbyReply(enabled: false, state: .off, peers: [])

    public init(node: NearbyNode, defaults: UserDefaults = .standard) {
        self.defaults = defaults
        core = NearbyCore(engine: FipsNodeEngine(node: node))
        let on = defaults.bool(forKey: Self.enabledKey)
        snapshot.enabled = on
        core.publish = { [weak self] state, peers in
            guard let self else { return }
            self.lock.lock()
            self.snapshot.state = state
            self.snapshot.peers = peers
            self.lock.unlock()
        }
    }

    public var isEnabled: Bool { defaults.bool(forKey: Self.enabledKey) }

    /// Call once the node is up (after FipsNodeStart returns 0).
    public func nodeStarted() { q.async { self.nodeUp = true; self.follow() } }

    /// Call before FipsNodeStop.
    public func nodeStopped() { q.sync { self.nodeUp = false; self.follow() } }

    public func setEnabled(_ on: Bool) {
        defaults.set(on, forKey: Self.enabledKey)
        lock.lock(); snapshot.enabled = on; lock.unlock()
        q.async { self.follow() }
    }

    public func status() -> NearbyReply {
        lock.lock(); defer { lock.unlock() }
        return snapshot
    }

    /// A Nearby app message: answers it and returns true. Anything else
    /// returns false untouched, for the tunnel's own handler.
    public func handle(_ message: Data, reply: ((Data?) -> Void)?) -> Bool {
        guard let req = NearbyRequest.decode(message) else { return false }
        if let on = req.nearby.set { setEnabled(on) }
        reply?(try? JSONEncoder().encode(status()))
        return true
    }

    /// Ticks every 2 s while the switch is on and the node runs; one last
    /// tick tears the radio down otherwise.
    private func follow() {
        let want = isEnabled && nodeUp
        if want, timer == nil {
            let t = DispatchSource.makeTimerSource(queue: q)
            t.schedule(deadline: .now(), repeating: 2)
            t.setEventHandler { [weak self] in self?.core.tick(enabled: true) }
            t.resume()
            timer = t
        } else if !want {
            timer?.cancel()
            timer = nil
            core.tick(enabled: false)
            if isEnabled {
                lock.lock(); snapshot.state = .waitingForNode; snapshot.peers = []; lock.unlock()
            }
        }
    }
}
