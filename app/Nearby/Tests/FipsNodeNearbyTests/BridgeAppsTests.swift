import XCTest
@testable import FipsNodeNearby

/// Home's "Apps using this node": the optional `app` field on the bridge,
/// the tunnel's per-run log, and the app's merged book.
final class BridgeAppsTests: XCTestCase {
    private func j(_ s: String) -> Data { Data(s.utf8) }

    func testAppFieldIsOptionalAndChangesNoRequest() {
        XCTAssertEqual(BridgeControl.parseWithApp(j(#"{"v":1,"op":"hello"}"#))?.app, "")
        let named = BridgeControl.parseWithApp(j(#"{"v":1,"op":"status","app":"  Nostr Vault \n"}"#))
        XCTAssertEqual(named?.request, .status)
        XCTAssertEqual(named?.app, "Nostr Vault")
        XCTAssertEqual(BridgeControl.parseWithApp(j(#"{"v":1,"op":"hello","app":"media.loge.dtcevents"}"#))?.app,
                       "media.loge.dtcevents")
        XCTAssertEqual(BridgeControl.parseWithApp(j(#"{"v":1,"op":"hello","app":42}"#))?.app, "", "not a string: unnamed")
        XCTAssertNil(BridgeControl.parseWithApp(j(#"{"v":2,"op":"hello","app":"x"}"#)), "a bad request is never logged")
    }

    func testNameIsCleanedAndCapped() {
        XCTAssertEqual(BridgeAppLog.name("a\u{0}b\u{7}c"), "abc")
        XCTAssertEqual(BridgeAppLog.name(String(repeating: "x", count: 500)).count, BridgeAppLog.maxName)
        XCTAssertEqual(BridgeAppLog.name(nil), "")
    }

    func testLogKeepsFirstAndLastSeen() {
        var log = BridgeAppLog()
        log.record("NV", now: Date(timeIntervalSince1970: 100))
        log.record("NV", now: Date(timeIntervalSince1970: 250))
        log.record("", now: Date(timeIntervalSince1970: 200))
        XCTAssertEqual(log.sorted, [BridgeApp(name: "NV", firstSeen: 100, lastSeen: 250),
                                    BridgeApp(name: "", firstSeen: 200, lastSeen: 200)])
        XCTAssertEqual(BridgeAppBook.parse(log.json()), log.sorted, "the tunnel's reply round-trips")
    }

    func testFloodOfNamesStaysBounded() {
        var log = BridgeAppLog()
        log.record("real", now: Date(timeIntervalSince1970: 10_000))
        for i in 0..<1000 { log.record("junk\(i)", now: Date(timeIntervalSince1970: Double(i))) }
        XCTAssertEqual(log.apps.count, BridgeAppLog.maxApps)
        XCTAssertNotNil(log.apps["real"], "the longest-quiet go first, not the one seen most recently")
    }

    func testBookMergesAcrossRuns() {
        let book = [BridgeApp(name: "NV", firstSeen: 50, lastSeen: 60)]
        let run = [BridgeApp(name: "NV", firstSeen: 100, lastSeen: 300), BridgeApp(name: "DTC", firstSeen: 200, lastSeen: 200)]
        XCTAssertEqual(BridgeAppBook.merge(book, run), [BridgeApp(name: "NV", firstSeen: 50, lastSeen: 300),
                                                        BridgeApp(name: "DTC", firstSeen: 200, lastSeen: 200)])
        XCTAssertEqual(BridgeAppBook.merge(run, []), BridgeAppBook.merge([], run))
    }

    func testBookPersists() {
        let d = UserDefaults(suiteName: "BridgeAppsTests")!
        d.removePersistentDomain(forName: "BridgeAppsTests")
        XCTAssertEqual(BridgeAppBook.load(d), [])
        let apps = [BridgeApp(name: "NV", firstSeen: 1, lastSeen: 2)]
        BridgeAppBook.save(apps, d)
        XCTAssertEqual(BridgeAppBook.load(d), apps)
    }
}
