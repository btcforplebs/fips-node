import XCTest
import NetworkExtension
@testable import FipsNodeApp

/// DNS override: with any set, the tunnel's DNS is the servers and nothing else,
/// for every domain, so a server that is down means no answer rather than the
/// network's resolver.
final class DnsOverrideTests: XCTestCase {
    private let a = "npub16d6rurpcv3f6800vzpkvqq94culd3ft7pvg6nu48luw2h06a3ghqltrc8x"
    private let b = "npub10yffd020a4ag8zcy75f9pruq3rnghvvhd5hphl9s62zgp35s560qrksp9u"
    private let st: [String: Any] = ["address": "fd62::1", "dns_server": "fd00::53"]

    func testServersAreTheOnlyOnesForEveryDomain() {
        let d = TunnelNetworkSettings.make(status: st, dns: true, dnsOverride: ["fd7f::1", "fd7f::2"]).dnsSettings
        XCTAssertEqual(d?.servers, ["fd7f::1", "fd7f::2"])
        XCTAssertEqual(d?.matchDomains, [""])
    }

    /// Servers picked but none usable: still never the network's resolver.
    func testNoUsableServerLeavesOnlyTheNodesResolver() {
        let d = TunnelNetworkSettings.make(status: st, dns: true, dnsOverride: []).dnsSettings
        XCTAssertEqual(d?.servers, ["fd00::53"])
        XCTAssertEqual(d?.matchDomains, [""])
    }

    func testOverrideOffIsStock() {
        let d = TunnelNetworkSettings.make(status: st, dns: true).dnsSettings
        XCTAssertEqual(d?.matchDomains, ["fips"])
    }

    func testParseKeepsOrderAndDropsWhatIsNotAnNpub() {
        XCTAssertEqual(DnsOverride.parse("\(b)\n fd00::53, nostr:\(a) npub1short \(b)"), [b, a])
        XCTAssertEqual(DnsOverride.parse(" ,\n"), [])
    }
}
