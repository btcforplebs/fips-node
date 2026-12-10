#if DEBUG
import Foundation
import FipsNodeStatus
import FipsNodeSettings

/// `-waysDemo YES` (Debug only): a running node with one peer on every way,
/// so the simulator (no tunnel) can show Ways to connect filled in.
struct WaysDemoSource: StatusSource {
    func nodeStatusJSON() async throws -> Data { Data(#"{"running":true,"npub":"npub1demo","uptime_s":754}"#.utf8) }

    func control(_ command: String) async throws -> Data {
        guard command == StatusSourceCommand.peers else { return Data("{}".utf8) }
        func peer(_ addr: String, _ npub: String, _ ta: String, _ rtt: Double, _ tx: Int, _ rx: Int, _ c: String = "connected") -> String {
            #"{"node_addr":"\#(addr)","npub":"\#(npub)","connectivity":"\#(c)","transport_type":"udp","transport_addr":"\#(ta)","stats":{"bytes_sent":\#(tx),"bytes_recv":\#(rx)},"mmp":{"srtt_ms":\#(rtt)}}"#
        }
        let drop = PublicNodes.middle?.npub ?? ""
        let pub = PublicBootstrap.recommended.map(\.npub)
        let peers = [
            peer("a1", "npub1lan", "192.168.1.42:4871", 4.2, 182_000, 240_500),
            peer("a2", "npub1ble", "[::1]:42117", 49, 21_300, 18_900),
            peer("a3", pub[1], "23.182.128.74:2121", 88, 1_240_000, 3_910_000),
            peer("a4", pub[6], "203.0.113.9:2121", 131, 410_000, 902_000, "stale"),
            peer("a5", drop, "162.243.8.222:2121", 87, 2_400_000, 7_100_000),
        ].joined(separator: ",")
        return Data(#"{"peers":[\#(peers)]}"#.utf8)
    }

    func logTail(maxLines: Int) async throws -> [String] { [] }
    func setRunning(_ on: Bool) async throws {}
}
#endif
