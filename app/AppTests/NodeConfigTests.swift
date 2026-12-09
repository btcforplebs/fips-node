import XCTest
import Yams
import FipsNodeSettings
@testable import FipsNodeApp

/// Zero setup (Tod 12-09): only a fresh install gets the droplet; saved
/// configs keep their peers.
@MainActor
final class NodeConfigTests: XCTestCase {
    private func defaults(_ name: String = #function) -> UserDefaults {
        let d = UserDefaults(suiteName: name)!
        d.removePersistentDomain(forName: name)
        return d
    }

    private func peers(_ yaml: String) -> [Peer] { ConfigStore(yaml: yaml).peers }

    func testFreshInstallDialsTheDropletOnly() throws {
        let d = defaults()
        let yaml = NodeConfig.loadOrCreate(d)
        XCTAssertEqual(yaml, NodeConfig.starterYAML)
        XCTAssertEqual(d.string(forKey: NodeConfig.defaultsKey), yaml)
        XCTAssertEqual(d.integer(forKey: NodeConfig.versionKey), NodeConfig.version)

        let drop = try XCTUnwrap(PublicNodes.middle)
        let p = peers(yaml)
        XCTAssertEqual(p.map(\.npub), ["npub1emh5ltshpq4fc304pm8gl7pxtfmpqqgz2xcm8kqm4mxwlde7zupqgrma73"])
        XCTAssertEqual(p.first?.npub, drop.npub)
        XCTAssertEqual(p.first?.addresses.map(\.transport), ["udp"])
        XCTAssertEqual(p.first?.addresses.map(\.addr), ["162.243.8.222:2121"])
        XCTAssertEqual(p.first?.viaNostr, false, "dialed directly, nothing posted on relays")
    }

    func testStarterKeepsThePhoneRules() async throws {
        for yaml in [NodeConfig.starterYAML, NodeConfig.starterYAMLv3] {
            XCTAssertNil(ConfigRules.problem(yaml, helpRoute: false))
            let root = try XCTUnwrap(try Yams.compose(yaml: yaml))
            let nostr = root["node"]?["rendezvous"]?["nostr"]
            XCTAssertEqual(nostr?["advertise"]?.bool, false, "never advertises")
            XCTAssertEqual(nostr?["policy"]?.string, "configured_only", "no open policy")
            XCTAssertEqual(root["transports"]?["udp"]?["public"]?.bool, false, "never public")
            XCTAssertEqual(root["transports"]?["udp"]?["advertise_on_nostr"]?.bool, false)
            XCTAssertEqual(root["transports"]?["udp"]?["bind_addr"]?.string, "0.0.0.0:0", "dials out from a random port")
            XCTAssertEqual(root["node"]?["leaf_only"]?.bool, true)
        }
        let report = await LocalValidator().validate(yaml: NodeConfig.starterYAML)
        XCTAssertTrue(report.canSave, report.issues.map(\.message).joined(separator: "; "))
    }

    func testExistingV3InstallKeepsItsPeers() {
        let d = defaults()
        let mine = NodeConfig.starterYAMLv3.replacingOccurrences(of: "peers: []",
            with: "peers:\n  - npub: \"npub1652840uyvry0wgnwa05t3q4yh7s7yg56z48w6xdlrpuxdfs4483spp0vv4\"\n    alias: Mac\n")
        for saved in [NodeConfig.starterYAMLv3, mine] {
            d.set(saved, forKey: NodeConfig.defaultsKey)
            d.set(3, forKey: NodeConfig.versionKey)
            XCTAssertEqual(NodeConfig.loadOrCreate(d), saved)
            XCTAssertFalse(d.string(forKey: NodeConfig.defaultsKey)!.contains("162.243.8.222"))
            XCTAssertEqual(d.integer(forKey: NodeConfig.versionKey), NodeConfig.version)
        }
    }

    func testOldStartersGetDNSButNoPeer() {
        let d = defaults()
        d.set(NodeConfig.starterYAMLv2, forKey: NodeConfig.defaultsKey)
        d.set(2, forKey: NodeConfig.versionKey)
        XCTAssertEqual(NodeConfig.loadOrCreate(d), NodeConfig.starterYAMLv3, "unedited v2: dns on, no droplet")

        let edited = NodeConfig.starterYAMLv2 + "# mine\n"
        d.set(edited, forKey: NodeConfig.defaultsKey)
        d.set(2, forKey: NodeConfig.versionKey)
        XCTAssertEqual(NodeConfig.loadOrCreate(d), edited, "edited v2 kept as is")
    }

    func testAdvancedIsOneKey() {
        let d = defaults()
        d.set(true, forKey: "fipsNodeStatus.advanced")
        XCTAssertTrue(AdvancedMode.migrate(d))
        XCTAssertTrue(d.bool(forKey: AdvancedMode.key))
        XCTAssertNil(d.object(forKey: "fipsNodeStatus.advanced"))
    }
}
