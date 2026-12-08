import XCTest
@testable import FipsNodeNearby

/// The fipsnode side: what may reach the node's `connect`, and reading its
/// answers. A fake node records every control call.
final class NearbyEngineTests: XCTestCase {
    let peer = "npub1" + String(repeating: "p", count: 58)

    final class FakeNode {
        var calls: [(String, String?)] = []
        var running = true
        var answers: [String: String] = [:]
        lazy var node = NearbyNode(
            statusJSON: { [unowned self] in
                Data(#"{"running":\#(self.running),"npub":"npub1\#(String(repeating: "q", count: 58))","uptime_s":7}"#.utf8)
            },
            control: { [unowned self] cmd, params, _ in
                self.calls.append((cmd, params))
                return (0, self.answers[cmd] ?? "{}")
            })
    }

    func testHotspotTakesOnlyPrivateOrLinkLocalIPv4Literals() {
        for ok in ["192.168.49.1:4242", "192.168.43.12:9", "10.0.0.7:4242", "172.20.10.2:51234", "172.31.255.1:1", "169.254.3.4:4242"] {
            XCTAssertTrue(FipsNodeEngine.isNearbyV4Address(ok), ok)
        }
        for bad in [
            "8.8.8.8:4242", "172.32.0.1:4242", "100.64.0.1:4242", "127.0.0.1:4242", "0.0.0.0:4242",
            "224.0.0.251:5353", "255.255.255.255:4242", "192.168.1.255:4242", "10.0.0.0:4242",
            "192.168.49.1:0", "192.168.49.1", "192.168.049.1:4242", "192.168.49.1:99999",
            "[fe80::1%en0]:4242", "[::ffff:8.8.8.8]:4242", "::ffff:192.168.1.2:4242", "[fd00::1]:4242",
            "relay.example:4242", "localhost:4242", "192.168.1.2.nip.io:4242", "", " 10.0.0.7:4242",
        ] {
            XCTAssertFalse(FipsNodeEngine.isNearbyV4Address(bad), bad)
        }
    }

    func testRelayAddressMustBeOneOfOurOpenRelays() {
        XCTAssertTrue(FipsNodeEngine.isLoopbackRelay("127.0.0.1:5000", open: [5000]))
        XCTAssertFalse(FipsNodeEngine.isLoopbackRelay("127.0.0.1:5001", open: [5000]), "a loopback port we did not open")
        XCTAssertFalse(FipsNodeEngine.isLoopbackRelay("127.0.0.1:0", open: [0]))
        XCTAssertFalse(FipsNodeEngine.isLoopbackRelay("127.0.0.2:5000", open: [5000]))
        XCTAssertFalse(FipsNodeEngine.isLoopbackRelay("10.0.0.7:5000", open: [5000]))
    }

    func testOpenRelayPortsFollowTheRelays() throws {
        let (x, _) = FakePipe.pair()
        let relay = try XCTUnwrap(NearbyRelay(pipe: x, enginePort: 9))
        XCTAssertTrue(NearbyRelay.openPorts.contains(relay.port))
        relay.close()
        XCTAssertFalse(NearbyRelay.openPorts.contains(relay.port))
    }

    func testConnectReachesTheNodeOnlyWhenAllowed() {
        let f = FakeNode()
        let e = FipsNodeEngine(node: f.node)
        XCTAssertNotEqual(e.connectLocal(npub: peer, address: "8.8.8.8:4242"), 0)
        XCTAssertNotEqual(e.connect(npub: peer, address: "127.0.0.1:1"), 0, "not our relay")
        XCTAssertNotEqual(e.connectLocal(npub: "npub1bad", address: "10.0.0.7:4242"), 0)
        XCTAssertTrue(f.calls.isEmpty, "nothing refused reached the node")
        XCTAssertEqual(e.connectLocal(npub: peer, address: "172.20.10.2:51234"), 0)
        XCTAssertEqual(f.calls.count, 1)
        XCTAssertEqual(f.calls[0].0, "connect")
        let params = try? JSONSerialization.jsonObject(with: Data((f.calls[0].1 ?? "").utf8)) as? [String: String]
        XCTAssertEqual(params, ["npub": peer, "address": "172.20.10.2:51234", "transport": "udp"])
    }

    func testStatusReadsPeersAndStoppedSkipsControl() {
        let f = FakeNode()
        f.answers["show_peers"] = #"{"peers":[{"npub":"\#(peer)"},{"npub":"\#(peer)"},{"npub":"junk"}]}"#
        let st = FipsNodeEngine(node: f.node).status()
        XCTAssertTrue(st.running)
        XCTAssertEqual(st.peers, [peer])
        XCTAssertEqual(st.uptime_s, 7)
        f.running = false
        f.calls = []
        XCTAssertEqual(FipsNodeEngine(node: f.node).status(), .stopped)
        XCTAssertTrue(f.calls.isEmpty)
    }

    func testUDPPortComesFromShowTransports() {
        let d = Data(#"{"transports":[{"type":"ethernet","local_addr":"10.0.0.2:9"},{"type":"udp","local_addr":"0.0.0.0:51234"}]}"#.utf8)
        XCTAssertEqual(FipsNodeEngine.parseUDPPort(d), 51234)
        XCTAssertNil(FipsNodeEngine.parseUDPPort(Data(#"{"transports":[{"type":"udp","local_addr":"0.0.0.0:0"}]}"#.utf8)))
        XCTAssertNil(FipsNodeEngine.parseUDPPort(Data(#"{"transports":[]}"#.utf8)), "empty YAML = no transports")
    }
}

final class NearbyWireTests: XCTestCase {
    func testOnlyANearbyEnvelopeIsTaken() {
        XCTAssertEqual(NearbyRequest.decode(NearbyRequest(set: true).encoded()), NearbyRequest(set: true))
        XCTAssertEqual(NearbyRequest.decode(Data(#"{"nearby":{}}"#.utf8)), NearbyRequest())
        XCTAssertNil(NearbyRequest.decode(Data(#"{"kind":"status"}"#.utf8)), "the tunnel's own requests pass through")
        XCTAssertNil(NearbyRequest.decode(Data(#"{"kind":"control","nearby":{}}"#.utf8)))
        XCTAssertNil(NearbyRequest.decode(Data("junk".utf8)))
    }

    func testServiceIsOffByDefaultAndKeepsTheChoice() throws {
        let d = try XCTUnwrap(UserDefaults(suiteName: "nearby-test-\(UUID())"))
        let node = NearbyNode(statusJSON: { nil }, control: { _, _, _ in (-3, "") })
        let s = NearbyService(node: node, defaults: d)
        XCTAssertFalse(s.status().enabled)
        var got: Data?
        XCTAssertFalse(s.handle(Data(#"{"kind":"status"}"#.utf8)) { got = $0 })
        XCTAssertNil(got)
        XCTAssertTrue(s.handle(NearbyRequest(set: true).encoded()) { got = $0 })
        XCTAssertEqual(try JSONDecoder().decode(NearbyReply.self, from: XCTUnwrap(got)).enabled, true)
        XCTAssertTrue(NearbyService(node: node, defaults: d).isEnabled, "kept across tunnel restarts")
    }

    func testLines() {
        XCTAssertEqual(NearbyReply.caption, "Nearby devices can see this device is here.")
        let p = { (l: Bool) in NearbyPeer(npub: "npub1" + String(repeating: l ? "p" : "q", count: 58), linked: l) }
        XCTAssertNil(NearbyReply(enabled: false, state: .off, peers: []).statusLine)
        XCTAssertEqual(NearbyReply(enabled: true, state: .waitingForNode, peers: []).statusLine, "Turn the node on to look for phones.")
        XCTAssertEqual(NearbyReply(enabled: true, state: .looking, peers: []).statusLine, "Looking for phones nearby…")
        XCTAssertEqual(NearbyReply(enabled: true, state: .looking, peers: [p(false)]).statusLine, "1 phone nearby, linking…")
        XCTAssertEqual(NearbyReply(enabled: true, state: .looking, peers: [p(true), p(false)]).statusLine, "2 phones nearby, 1 linked")
    }
}

@MainActor
final class NearbyModelTests: XCTestCase {
    /// A set lost while the tunnel restarted is resent until the tunnel agrees.
    func testLostSetIsResent() async throws {
        let d = try XCTUnwrap(UserDefaults(suiteName: "nearby-model-\(UUID())"))
        var tunnelOn = false
        var up = false
        var sent: [NearbyRequest] = []
        let m = NearbyModel(defaults: d) { data in
            let req = try JSONDecoder().decode(NearbyRequest.self, from: data)
            sent.append(req)
            guard up else { throw URLError(.notConnectedToInternet) }
            if let s = req.nearby.set { tunnelOn = s }
            return try JSONEncoder().encode(NearbyReply(enabled: tunnelOn, state: .looking, peers: []))
        }
        m.setEnabled(true)
        try await Task.sleep(for: .milliseconds(50))
        XCTAssertFalse(tunnelOn, "the first set hit a restarting tunnel")
        up = true
        XCTAssertEqual(m.pendingSet(), true)
        // one poll round
        await m.pollOnceForTest()
        XCTAssertTrue(tunnelOn)
        XCTAssertNil(m.pendingSet(), "agreed: polls only read now")
    }
}
