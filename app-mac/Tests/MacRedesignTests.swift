import XCTest
import FipsNodeStatus

/// The Mac's side of the fips-android layout: Home's words, the Ways page's
/// LAN line, the pages, and the shared iPhone parts as the Mac builds them.
@MainActor
final class MacRedesignTests: XCTestCase {
    func testHomeTitleAndSubtitle() {
        XCTAssertEqual(MacHomeText.title(running: false, busy: false, turningOff: false), "FIPS is off")
        XCTAssertEqual(MacHomeText.title(running: true, busy: false, turningOff: false), "FIPS is on")
        XCTAssertEqual(MacHomeText.title(running: false, busy: true, turningOff: false), "Turning on…")
        XCTAssertEqual(MacHomeText.title(running: true, busy: true, turningOff: true), "Turning off…")
        XCTAssertEqual(MacHomeText.subtitle(running: false, busy: false, linked: 0, saved: 0), "Click to join the mesh")
        XCTAssertEqual(MacHomeText.subtitle(running: true, busy: false, linked: 0, saved: 0), "Waiting for your iPhone to link")
        XCTAssertEqual(MacHomeText.subtitle(running: true, busy: false, linked: 0, saved: 2), "Looking for peers")
        XCTAssertNil(MacHomeText.subtitle(running: true, busy: false, linked: 1, saved: 0))
        XCTAssertNil(MacHomeText.subtitle(running: false, busy: true, linked: 0, saved: 0))
    }

    func testHomeHints() {
        XCTAssertEqual(MacHomeText.peersHint(running: true, linked: 2, saved: 0), "2 linked")
        XCTAssertEqual(MacHomeText.peersHint(running: false, linked: 0, saved: 3), "3 added")
        XCTAssertEqual(MacHomeText.peersHint(running: false, linked: 0, saved: 0), "None yet")
        XCTAssertEqual(MacHomeText.waysHint(port: 41234), "LAN on port 41234")
        XCTAssertEqual(MacHomeText.waysHint(port: nil), "Needs a fixed UDP port")
    }

    func testLANLine() {
        XCTAssertEqual(MacWays.lanLine(port: nil, hosts: ["192.168.1.20"], running: true, stats: nil),
                       "Set a fixed UDP port under Advanced › Settings.")
        XCTAssertEqual(MacWays.lanLine(port: 41234, hosts: ["192.168.1.20"], running: false, stats: nil),
                       "Phones on this Wi-Fi dial 192.168.1.20:41234. Turn FIPS on to answer.")
        XCTAssertEqual(MacWays.lanLine(port: 41234, hosts: [], running: true, stats: nil),
                       "Waiting for a phone at No Wi-Fi or Ethernet address")
        var s = WayStats()
        s.peers = 1; s.linked = 1; s.bestRTTms = 4.2
        XCTAssertEqual(MacWays.lanLine(port: 41234, hosts: ["192.168.1.20", "10.0.0.5"], running: true, stats: s),
                       "1 linked · 4.2 ms · 192.168.1.20:41234, 10.0.0.5:41234")
    }

    func testAPhoneDialingTheMacOnTheLANCountsAsLAN() throws {
        let p = try StatusParser.peers(Data(#"{"peers":[{"node_addr":"a1","npub":"npub1phone","transport_type":"udp","transport_addr":"192.168.1.42:51000","connectivity":"connected"}]}"#.utf8))
        XCTAssertEqual(Ways.classify(p[0], droplet: nil, publicNpubs: []), .lan)
    }

    func testPagesAndTheMacWords() {
        XCTAssertEqual(MacPage(rawValue: "pair"), .pair)
        XCTAssertNil(MacPage(rawValue: "node"), "an old tab name opens Home")
        XCTAssertTrue(PeersWords.noPeersYet.contains("iPhone"))
        XCTAssertFalse(PeersWords.publicNodes.contains("phone"), "the Mac page never says this phone")
        XCTAssertTrue(SetupStep.vpn.body.hasPrefix("macOS asks"))
    }
}
