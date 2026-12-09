import XCTest
import Darwin
@testable import FipsNodeNearby

private let own = "npub1gc6mxzg5rqwhsvvqegym87eqxdur87zmdytj57s9hlyklt9dur3s8ffyuu"
private let peer = "npub1qtncn7xt6gk2wlcmxvf49pxp8ux3jh8yhvsr9cc3k8236zfvjklqwks8mj"

final class BridgeControlParseTests: XCTestCase {
    func j(_ s: String) -> Data { Data(s.utf8) }
    func testParse() {
        XCTAssertEqual(BridgeControl.parse(j(#"{"v":1,"op":"hello"}"#)), .hello)
        XCTAssertEqual(BridgeControl.parse(j(#"{"v":1,"op":"dial","npub":"\#(peer)","port":42402}"#)), .dial(npub: peer, port: 42402))
    }
    func testRefusesOutsideTheContract() {
        XCTAssertNil(BridgeControl.parse(j(#"{"v":2,"op":"hello"}"#)))
        XCTAssertNil(BridgeControl.parse(j(#"{"op":"hello"}"#)))
        XCTAssertNil(BridgeControl.parse(j(#"{"v":1,"op":"dial","npub":"\#(peer)","port":2121}"#)), "engine/other ports")
        XCTAssertNil(BridgeControl.parse(j(#"{"v":1,"op":"dial","npub":"\#(peer)","port":42900}"#)))
        XCTAssertNil(BridgeControl.parse(j(#"{"v":1,"op":"dial","npub":"nsec1abc","port":42402}"#)))
        XCTAssertNil(BridgeControl.parse(j(#"{"v":1,"op":"dial","npub":"\#(peer)"}"#)))
        XCTAssertNil(BridgeControl.parse(j(#"{"v":1,"op":"connect","npub":"\#(peer)","port":42402}"#)))
        XCTAssertNil(BridgeControl.parse(Data(repeating: 0x20, count: 600)), "oversize")
        XCTAssertNil(BridgeControl.parse(j("junk")))
    }
    func testBridgeAddressRule() {
        XCTAssertTrue(FipsNodeEngine.isBridgeRelay("127.0.0.1:42100"))
        XCTAssertTrue(FipsNodeEngine.isBridgeRelay("127.0.0.1:42899"))
        XCTAssertFalse(FipsNodeEngine.isBridgeRelay("127.0.0.1:42099"))
        XCTAssertFalse(FipsNodeEngine.isBridgeRelay("192.168.1.5:42402"))
        XCTAssertFalse(FipsNodeEngine.isBridgeRelay("127.0.0.2:42402"))
        XCTAssertFalse(FipsNodeEngine.isBridgeRelay("[::1]:42402"))
    }
}

final class BridgeLimiterTests: XCTestCase {
    let t0 = Date(timeIntervalSince1970: 1_000)
    func testRedialSpacingOwnAndCap() {
        var l = BridgeLimiter()
        XCTAssertEqual(l.check(npub: peer, own: own, now: t0), .ok)
        XCTAssertEqual(l.check(npub: peer, own: own, now: t0 + 1), .tooSoon)
        XCTAssertEqual(l.check(npub: peer, own: own, now: t0 + 2), .ok)
        XCTAssertEqual(l.check(npub: own, own: own, now: t0 + 3), .own)
        for i in 1..<BridgeLimiter.maxPeers { XCTAssertEqual(l.check(npub: "n\(i)", own: own, now: t0 + 10 + Double(i)), .ok) }
        XCTAssertEqual(l.check(npub: "one-too-many", own: own, now: t0 + 100), .full)
        XCTAssertEqual(l.check(npub: peer, own: own, now: t0 + 100), .ok, "known peers may re-dial when full")
        l.reset()
        XCTAssertEqual(l.check(npub: "one-too-many", own: own, now: t0 + 200), .ok)
    }
    func testRateCap() {
        var l = BridgeLimiter()
        for i in 0..<BridgeLimiter.perSecond { _ = l.check(npub: "x\(i % 5)", own: own, now: t0) }
        XCTAssertEqual(l.check(npub: peer, own: own, now: t0 + 0.5), .rateLimited)
        XCTAssertEqual(l.check(npub: peer, own: own, now: t0 + 1.1), .ok)
    }
}

/// The real socket service on a spare port, over a fake node.
final class BridgeControlServiceTests: XCTestCase {
    final class Calls: @unchecked Sendable { var connects: [String] = []; let lock = NSLock() }

    func makeService(port: UInt16, calls: Calls) -> BridgeControlService {
        let node = NearbyNode(
            statusJSON: { Data(#"{"running":true,"npub":"\#(own)","uptime_s":5}"#.utf8) },
            control: { cmd, params, _ in
                switch cmd {
                case "show_peers": return (0, #"{"peers":[]}"#)
                case "show_transports": return (0, #"{"transports":[{"type":"udp","local_addr":"0.0.0.0:61234"}]}"#)
                case "connect": calls.lock.withLock { calls.connects.append(params ?? "") }; return (0, "{}")
                default: return (-1, "")
                }
            })
        return BridgeControlService(node: node, port: port)
    }

    func client() -> Int32 {
        let s = socket(AF_INET, SOCK_DGRAM, 0)
        var a = NearbyRelay.loopback(port: 0)
        _ = withUnsafePointer(to: &a) { $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { Darwin.bind(s, $0, socklen_t(MemoryLayout<sockaddr_in>.size)) } }
        var tv = timeval(tv_sec: 3, tv_usec: 0)
        setsockopt(s, SOL_SOCKET, SO_RCVTIMEO, &tv, socklen_t(MemoryLayout<timeval>.size))
        return s
    }

    func ask(_ s: Int32, _ text: String, port: UInt16) -> [String: Any]? {
        var to = NearbyRelay.loopback(port: port)
        let d = Array(text.utf8)
        _ = withUnsafePointer(to: &to) { $0.withMemoryRebound(to: sockaddr.self, capacity: 1) { Darwin.sendto(s, d, d.count, 0, $0, socklen_t(MemoryLayout<sockaddr_in>.size)) } }
        var buf = [UInt8](repeating: 0, count: 600)
        let n = Darwin.recv(s, &buf, buf.count, 0)
        guard n > 0 else { return nil }
        return (try? JSONSerialization.jsonObject(with: Data(buf[0..<n]))) as? [String: Any]
    }

    func testHelloThenDial() throws {
        let calls = Calls()
        let svc = makeService(port: 44240, calls: calls)
        svc.start(); defer { svc.stop() }
        Thread.sleep(forTimeInterval: 0.2)
        let c = client(); defer { close(c) }

        let hello = try XCTUnwrap(ask(c, #"{"v":1,"op":"hello"}"#, port: 44240))
        XCTAssertEqual(hello["npub"] as? String, own)
        XCTAssertEqual(hello["udp"] as? Int, 61234)

        let dial = try XCTUnwrap(ask(c, #"{"v":1,"op":"dial","npub":"\#(peer)","port":42407}"#, port: 44240))
        XCTAssertEqual(dial["rc"] as? Int, 0)
        XCTAssertEqual(calls.connects, [#"{"address":"127.0.0.1:42407","npub":"\#(peer)","transport":"udp"}"#])

        let again = try XCTUnwrap(ask(c, #"{"v":1,"op":"dial","npub":"\#(peer)","port":42407}"#, port: 44240))
        XCTAssertEqual(again["rc"] as? Int, -2, "too soon")
        let self_ = try XCTUnwrap(ask(c, #"{"v":1,"op":"dial","npub":"\#(own)","port":42407}"#, port: 44240))
        XCTAssertEqual(self_["why"] as? String, "own")
        XCTAssertEqual(calls.connects.count, 1)

        XCTAssertNil(ask(c, #"{"v":1,"op":"dial","npub":"\#(peer)","port":2121}"#, port: 44240), "out of range: no answer, no dial")
        XCTAssertEqual(calls.connects.count, 1)
    }
}
