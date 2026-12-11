import SwiftUI
import FipsNodeStatus
import FipsNodeSettings

/// Ways to connect on the Mac, after the iPhone's page (fips-android's
/// LanesScreen): one panel per kind of way, each row with its glyph, what it
/// is doing now, read from show_peers (`Ways`, shared with the iPhone).
///
/// The Mac's ways differ (MacConfigRules, Logen's B): it listens on one
/// fixed UDP port on the home network and finds no one by itself. No
/// Bonjour, no Bluetooth, no Nostr. So there are no switches here: the LAN
/// row says where phones dial it, and the internet rows count the peers its
/// config lists.
struct MacWaysPage: View {
    @State var model: WaysModel
    let yaml: String
    let port: Int?
    /// This Mac's LAN addresses (LANAddresses, read again on every draw).
    let hosts: [String]
    let back: () -> Void

    private var configured: [Way: Int] {
        Ways.configured(yaml, droplet: PublicNodes.middle?.npub,
                        publicNpubs: Set(PublicBootstrap.recommended.map(\.npub)))
    }

    var body: some View {
        Page("Ways to connect", back: back) {
            Panel("This network") {
                row(.lan, title: "LAN · UDP",
                    line: MacWays.lanLine(port: port, hosts: hosts, running: model.running, stats: model.stats[.lan]))
            }
            Panel("Internet") {
                ForEach(Array([Way.publicNodes, .droplet, .manual].enumerated()), id: \.element) { i, way in
                    if i > 0 { Divider().overlay(FipsNodeTheme.border) }
                    row(way, title: way.title,
                        line: Ways.line(way, on: true, nodeRunning: model.running, stats: model.stats[way],
                                        configured: configured[way] ?? 0))
                }
            }
            Panel {
                Quiet(MacWays.footer)
            }
        }
        .onAppear { model.start() }
        .onDisappear { model.stop() }
    }

    private func row(_ way: Way, title: String, line: String) -> some View {
        let linked = model.running && (model.stats[way]?.linked ?? 0) > 0
        return HStack(spacing: 14) {
            Image(systemName: way.glyph)
                .font(.title3)
                .frame(width: 28)
                .foregroundStyle(linked ? FipsNodeTheme.cyanBright : FipsNodeTheme.cyan)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).foregroundStyle(FipsNodeTheme.textPrimary)
                Text(line)
                    .font(.footnote)
                    .foregroundStyle(FipsNodeTheme.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .contentTransition(.opacity)
                    .textSelection(.enabled)
            }
            Spacer(minLength: 0)
        }
        .padding(.vertical, 2)
        .accessibilityElement(children: .combine)
    }
}

/// The Mac page's own words. Pure, so they are tested.
enum MacWays {
    static let footer = "This Mac never posts where it is: no relays, no adverts, and it never asks the router to open a port. Phones on this Wi-Fi reach it from its QR (Link your iPhone). Bluetooth and finding nodes by themselves are on the iPhone only. Change the internet peers on Peers, or under Advanced › Settings."

    static func lanLine(port: Int?, hosts: [String], running: Bool, stats: WayStats?) -> String {
        guard let port else { return "Set a fixed UDP port under Advanced › Settings." }
        let at = hosts.isEmpty ? "No Wi-Fi or Ethernet address" : hosts.map { "\($0):\(port)" }.joined(separator: ", ")
        if !running { return "Phones on this Wi-Fi dial \(at). Turn FIPS on to answer." }
        guard let s = stats, s.peers > 0 else { return "Waiting for a phone at \(at)" }
        return Ways.line(.lan, on: true, nodeRunning: true, stats: s, configured: nil) + " · \(at)"
    }
}
