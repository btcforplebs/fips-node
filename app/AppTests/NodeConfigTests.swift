import XCTest
import Yams
import FipsNode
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

    let me = "npub1652840uyvry0wgnwa05t3q4yh7s7yg56z48w6xdlrpuxdfs4483spp0vv4"

    /// Without the npub (Keychain locked on first launch): the v4 droplet
    /// starter, kept at v4 so the next launch adds the public nodes.
    func testFreshInstallWithoutAnNpubDialsTheDropletOnly() throws {
        let d = defaults()
        let yaml = NodeConfig.loadOrCreate(d, npub: nil)
        XCTAssertEqual(yaml, NodeConfig.starterYAML)
        XCTAssertEqual(d.string(forKey: NodeConfig.defaultsKey), yaml)
        XCTAssertEqual(d.integer(forKey: NodeConfig.versionKey), 4)

        let drop = try XCTUnwrap(PublicNodes.middle)
        let p = peers(yaml)
        XCTAssertEqual(p.map(\.npub), ["npub1emh5ltshpq4fc304pm8gl7pxtfmpqqgz2xcm8kqm4mxwlde7zupqgrma73"])
        XCTAssertEqual(p.first?.npub, drop.npub)
        XCTAssertEqual(p.first?.addresses.map(\.transport), ["udp"])
        XCTAssertEqual(p.first?.addresses.map(\.addr), ["162.243.8.222:2121"])
        XCTAssertEqual(p.first?.viaNostr, false, "dialed directly, nothing posted on relays")

        XCTAssertEqual(NodeConfig.loadOrCreate(d, npub: me), NodeConfig.starter(npub: me), "next launch: upgraded")
        XCTAssertEqual(d.integer(forKey: NodeConfig.versionKey), NodeConfig.version)
    }

    /// v5 (Tod 12-10): the droplet plus this phone's two recommended nodes,
    /// via their Nostr adverts on offchain.pub; nothing advertised.
    func testFreshInstallAlsoDialsTwoRecommendedNodes() throws {
        let d = defaults()
        let yaml = NodeConfig.loadOrCreate(d, npub: me)
        XCTAssertEqual(yaml, NodeConfig.starter(npub: me))
        XCTAssertEqual(d.integer(forKey: NodeConfig.versionKey), 5)
        let p = peers(yaml)
        XCTAssertEqual(p.count, 3)
        XCTAssertEqual(p.first?.npub, PublicNodes.middle?.npub, "the droplet stays, first")
        XCTAssertEqual(p.first?.viaNostr, false)
        let picks = Array(p.dropFirst())
        XCTAssertEqual(picks.map(\.npub), PublicBootstrap.pick(ownNpub: me).map(\.npub))
        XCTAssertEqual(picks.map(\.alias), ["FIPS test-us02 (join.fips.network)", "FIPS test-us04 (join.fips.network)"])
        for pk in picks {
            XCTAssertEqual(pk.viaNostr, true, "addresses come from the advert")
            XCTAssertTrue(pk.addresses.isEmpty)
        }
        let root = try XCTUnwrap(try Yams.compose(yaml: yaml))
        let relays = root["node"]?["rendezvous"]?["nostr"]?["advert_relays"]?.sequence?.compactMap(\.string)
        XCTAssertEqual(relays, ["wss://relay.primal.net", "wss://relay.btcforplebs.com", "wss://offchain.pub"])
        XCTAssertEqual(root["node"]?["rendezvous"]?["nostr"]?["dm_relays"]?.sequence?.count, 2, "dm relays unchanged")
        XCTAssertNil(root["transports"]?["tcp"], "UDP only: an advert's TCP endpoint is never used")
    }

    func testUneditedV4UpgradesEditedV4DoesNot() {
        let d = defaults()
        d.set(NodeConfig.starterYAML, forKey: NodeConfig.defaultsKey)
        d.set(4, forKey: NodeConfig.versionKey)
        XCTAssertEqual(NodeConfig.loadOrCreate(d, npub: nil), NodeConfig.starterYAML, "no npub yet: wait")
        XCTAssertEqual(d.integer(forKey: NodeConfig.versionKey), 4)
        XCTAssertEqual(NodeConfig.loadOrCreate(d, npub: me), NodeConfig.starter(npub: me))
        XCTAssertEqual(d.integer(forKey: NodeConfig.versionKey), 5)
        XCTAssertEqual(NodeConfig.loadOrCreate(d, npub: me), NodeConfig.starter(npub: me), "stable")

        let edited = NodeConfig.starterYAML + "# mine\n"
        d.set(edited, forKey: NodeConfig.defaultsKey)
        d.set(4, forKey: NodeConfig.versionKey)
        XCTAssertEqual(NodeConfig.loadOrCreate(d, npub: me), edited, "edited v4 kept as is")
        XCTAssertEqual(d.integer(forKey: NodeConfig.versionKey), 5)
    }

    /// Bit for bit fips-android's `bootstrap::pick` (vectors from its Rust at
    /// 5c5eda0, run 12-10), so a phone picks the same two on either platform.
    func testPicksMatchAndroid() {
        let vectors: [(String, [String])] = [
            ("npub10ajq0000000000000000000000000000000000000000000000000agnk", ["test-us02", "test-uk01"]),
            ("npub1emh5ltshpq4fc304pm8gl7pxtfmpqqgz2xcm8kqm4mxwlde7zupqgrma73", ["test-us03", "test-us01"]),
            ("npub1652840uyvry0wgnwa05t3q4yh7s7yg56z48w6xdlrpuxdfs4483spp0vv4", ["test-us02", "test-us04"]),
            ("npub1qqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqqq", ["test-us03", "test-uk01"]),
        ]
        for (npub, want) in vectors {
            XCTAssertEqual(PublicBootstrap.pick(ownNpub: npub).map(\.name), want, npub)
        }
    }

    func testPicksAreTwoOneWithTCPAndSpread() {
        var seen = Set<String>()
        // Random-looking npubs, as real keys are (Android's test uses fresh
        // keys): FNV-1a barely moves its high bits for inputs that differ only
        // in the last character, so sequential fake npubs would not spread.
        let charset = Array("qpzry9x8gf2tvdw0s3jn54khce6mua7l")
        var rng = SystemRandomNumberGenerator()
        for _ in 0..<300 {
            let npub = "npub1" + String((0..<58).map { _ in charset.randomElement(using: &rng)! })
            let p = PublicBootstrap.pick(ownNpub: npub)
            XCTAssertEqual(p.count, 2)
            XCTAssertNotEqual(p[0].npub, p[1].npub)
            XCTAssertTrue(p.contains(where: \.tcp))
            XCTAssertEqual(PublicBootstrap.pick(ownNpub: npub), p)
            p.forEach { seen.insert($0.name) }
        }
        XCTAssertEqual(seen.count, PublicBootstrap.recommended.count, "phones spread over every node")
        XCTAssertEqual(Set(PublicBootstrap.recommended.map(\.npub)).count, 7)
    }

    func testStarterKeepsThePhoneRules() async throws {
        for yaml in [NodeConfig.starterYAML, NodeConfig.starterYAMLv3, NodeConfig.starter(npub: me)] {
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
        for yaml in [NodeConfig.starterYAML, NodeConfig.starter(npub: me)] {
            let report = await LocalValidator().validate(yaml: yaml)
            XCTAssertTrue(report.canSave, report.issues.map(\.message).joined(separator: "; "))
        }
        // The engine itself (the same checks as start): a via_nostr peer with
        // no addresses needs nostr enabled, which the starter has.
        for yaml in [NodeConfig.starterYAML, NodeConfig.starter(npub: me)] {
            var err: UnsafeMutablePointer<CChar>?
            let rc = FipsNodeValidateConfig(yaml, &err)
            let why = err.map { String(cString: $0) } ?? ""
            FipsNodeFreeString(err)
            XCTAssertEqual(rc, 0, why)
        }
    }

    func testExistingV3InstallKeepsItsPeers() {
        let d = defaults()
        let mine = NodeConfig.starterYAMLv3.replacingOccurrences(of: "peers: []",
            with: "peers:\n  - npub: \"npub1652840uyvry0wgnwa05t3q4yh7s7yg56z48w6xdlrpuxdfs4483spp0vv4\"\n    alias: Mac\n")
        for saved in [NodeConfig.starterYAMLv3, mine] {
            d.set(saved, forKey: NodeConfig.defaultsKey)
            d.set(3, forKey: NodeConfig.versionKey)
            XCTAssertEqual(NodeConfig.loadOrCreate(d, npub: me), saved)
            XCTAssertFalse(d.string(forKey: NodeConfig.defaultsKey)!.contains("162.243.8.222"))
            XCTAssertEqual(d.integer(forKey: NodeConfig.versionKey), NodeConfig.version)
        }
    }

    func testOldStartersGetDNSButNoPeer() {
        let d = defaults()
        d.set(NodeConfig.starterYAMLv2, forKey: NodeConfig.defaultsKey)
        d.set(2, forKey: NodeConfig.versionKey)
        XCTAssertEqual(NodeConfig.loadOrCreate(d, npub: nil), NodeConfig.starterYAMLv3, "unedited v2: dns on, no droplet")

        let edited = NodeConfig.starterYAMLv2 + "# mine\n"
        d.set(edited, forKey: NodeConfig.defaultsKey)
        d.set(2, forKey: NodeConfig.versionKey)
        XCTAssertEqual(NodeConfig.loadOrCreate(d, npub: nil), edited, "edited v2 kept as is")
    }

    func testAdvancedIsOneKey() {
        let d = defaults()
        d.set(true, forKey: "fipsNodeStatus.advanced")
        XCTAssertTrue(AdvancedMode.migrate(d))
        XCTAssertTrue(d.bool(forKey: AdvancedMode.key))
        XCTAssertNil(d.object(forKey: "fipsNodeStatus.advanced"))
    }
}
