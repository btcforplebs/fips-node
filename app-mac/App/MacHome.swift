import SwiftUI
import FipsNodeStatus
import FipsNodeSettings

/// The window's pages. One at a time, like fips-android's MainActivity (and
/// the iPhone's Home with pages pushed from it): Home, and the pages opened
/// from it with a back arrow. The menu bar's Show QR opens `.pair`.
enum MacPage: String, CaseIterable { case home, peers, ways, pair, advanced
    static let key = "fipsNodeMac.page"
}

/// Home on the Mac, after the iPhone's NodeHome (fips-android's HomeScreen):
/// the power ring over the mesh, what the node is doing, its numbers and
/// npub, then the pages. Link your iPhone stands where the iPhone has Link a
/// Device: here the phone scans the Mac, not the other way round.
struct MacHome: View {
    let node: NodeModel
    let store: ConfigStore
    let port: Int?
    let banner: String?
    @Binding var page: MacPage
    /// The first click on the ring, before the VPN prompt.
    @State private var setup: SetupStep?
    @AppStorage(AdvancedMode.key) private var advancedOn = false
    @AppStorage(SetupStep.doneKey) private var setupDone = false

    var body: some View {
        ScrollView {
            VStack(spacing: 0) {
                if let banner { Banner(text: banner).padding(.bottom, 12) }
                PowerRing(on: node.shownOn, changing: node.changing, stopping: node.turningOff) { toggle() }
                    .frame(maxWidth: .infinity)
                    .frame(height: 264)
                    .background {
                        MeshBackground(linked: node.running && node.linked > 0, centerY: 0.5)
                            .frame(width: 480, height: 320)
                            .animation(.easeInOut(duration: 0.6), value: node.running && node.linked > 0)
                    }
                    .help(node.shownOn ? "Turn FIPS off" : "Turn FIPS on")

                Text(MacHomeText.title(running: node.running, busy: node.busy, turningOff: node.turningOff))
                    .font(.title2.weight(.semibold)).foregroundStyle(FipsNodeTheme.textPrimary)
                    .padding(.top, 18)
                    .contentTransition(.opacity)
                if let subtitle = MacHomeText.subtitle(running: node.running, busy: node.busy,
                                                       linked: node.linked, saved: store.peers.count) {
                    Text(subtitle).font(.callout).foregroundStyle(FipsNodeTheme.textSecondary).padding(.top, 4)
                }
                if let problem = node.problem {
                    Text(problem).font(.footnote).foregroundStyle(FipsNodeTheme.amber)
                        .multilineTextAlignment(.center).padding(.top, 6)
                }
                Spacer().frame(height: 22)

                VStack(spacing: 10) {
                    if node.running {
                        StatsStrip(stats: stats)
                        if let npub = node.npub {
                            CopyRow(label: "Address (npub)", value: npub, shown: NodeFormat.short(npub))
                                .padding(.horizontal, 14).padding(.vertical, 2)
                                .background(FipsNodeTheme.panel, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                        }
                    }
                    Button { page = .pair } label: {
                        Label("Link your iPhone", systemImage: "qrcode")
                    }
                    .buttonStyle(FilledButtonStyle())
                    LinkRow(label: "Peers", hint: MacHomeText.peersHint(running: node.running, linked: node.linked,
                                                                         saved: store.peers.count)) { page = .peers }
                    LinkRow(label: "Ways to connect", hint: MacHomeText.waysHint(port: port)) { page = .ways }
                }

                Spacer().frame(height: 28)
                VStack(spacing: 10) {
                    MacAdvancedPanel()
                    if advancedOn {
                        LinkRow(label: "Node, Settings and Key") { page = .advanced }
                            .transition(.opacity)
                    }
                }
            }
            .padding(.horizontal, 24)
            .padding(.top, node.running ? 16 : 56)
            .padding(.bottom, 20)
            .frame(maxWidth: 560)
            .frame(maxWidth: .infinity)
            .animation(.easeInOut(duration: 0.25), value: node.running)
        }
        .background(FipsNodeTheme.page)
        .overlay {
            if let setup {
                SetupCard(step: setup, index: 0, count: 1,
                          onAllow: { self.setup = nil; setupDone = true; Task { await node.set(true) } },
                          onSkip: { self.setup = nil })
            }
        }
        .onChange(of: node.running) { _, running in if running { setupDone = true } }
    }

    private var stats: [StatsStrip.Stat] {
        var out = [StatsStrip.Stat(label: "Peers", value: "\(node.linked)")]
        if let up = node.uptimeS { out.append(.init(label: "Up", value: NodeFormat.duration(up))) }
        if let best = PeerPaths.bestRTT(node.peers) { out.append(.init(label: "Best ping", value: NodeFormat.ms(best))) }
        return out
    }

    /// The first start shows one card (the VPN prompt is the only thing the
    /// Mac asks for). Not now leaves FIPS off; the next click shows it again.
    private func toggle() {
        if node.shownOn { Task { await node.set(false) }; return }
        if !setupDone { setup = .vpn; return }
        Task { await node.set(true) }
    }

    /// For stills: Home with its setup card up.
    func showingSetupForStills() -> Self {
        var copy = self
        copy._setup = State(initialValue: .vpn)
        return copy
    }
}

/// The one Advanced switch (the same `AdvancedMode.key` as Settings and
/// Node), drawn full width with the Mac's own footer: the shared
/// AdvancedPanel sizes to its label on macOS and speaks of Scan or Paste.
struct MacAdvancedPanel: View {
    @AppStorage(AdvancedMode.key) private var on = false

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 12) {
                Image(systemName: "slider.horizontal.3")
                    .foregroundStyle(FipsNodeTheme.page)
                    .frame(width: 28, height: 28)
                    .background(FipsNodeTheme.cyan, in: RoundedRectangle(cornerRadius: 7, style: .continuous))
                    .accessibilityHidden(true)
                Text("Advanced").foregroundStyle(FipsNodeTheme.textPrimary)
                Spacer(minLength: 8)
                Toggle("Advanced", isOn: $on.animation())
                    .toggleStyle(.switch).labelsHidden().tint(FipsNodeTheme.green)
            }
            .padding(.horizontal, 16).padding(.vertical, 10)
            .background(FipsNodeTheme.panel, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            Text(on ? MacHomeText.advancedOn : MacHomeText.advancedOff)
                .font(.footnote)
                .foregroundStyle(FipsNodeTheme.textSecondary)
                .padding(.horizontal, 16)
                .fixedSize(horizontal: false, vertical: true)
        }
    }
}

/// Home's words on the Mac. Pure, so they are tested.
enum MacHomeText {
    static let advancedOff = "Simple: on and off, peers and the iPhone code. Turn on for every setting, the config file, the node's details and the node key."
    static let advancedOn = "Showing every setting, the config file, the node's details and the node key."

    static func title(running: Bool, busy: Bool, turningOff: Bool) -> String {
        if busy { return turningOff ? "Turning off…" : "Turning on…" }
        return running ? "FIPS is on" : "FIPS is off"
    }

    /// The Mac finds no one by itself: the iPhone dials it from its QR.
    static func subtitle(running: Bool, busy: Bool, linked: Int, saved: Int) -> String? {
        if busy { return nil }
        if !running { return "Click to join the mesh" }
        if linked == 0 && saved == 0 { return "Waiting for your iPhone to link" }
        if linked == 0 { return "Looking for peers" }
        return nil
    }

    static func peersHint(running: Bool, linked: Int, saved: Int) -> String {
        if running { return "\(linked) linked" }
        return saved > 0 ? "\(saved) added" : "None yet"
    }

    static func waysHint(port: Int?) -> String {
        port.map { "LAN on port \($0)" } ?? "Needs a fixed UDP port"
    }
}

/// Behind Advanced, one page: the node's details, every setting and the
/// node key, as tabs (the iPhone's Advanced screens). The iPhone's DNS tab
/// is not here: the Mac tunnel has no DNS override.
struct MacAdvancedPage<Node: View, Settings: View, Key: View>: View {
    let back: () -> Void
    @ViewBuilder let nodeTab: () -> Node
    @ViewBuilder let settingsTab: () -> Settings
    @ViewBuilder let keyTab: () -> Key
    @AppStorage("fipsNodeMac.advancedTab") private var tab = "node"
    @AppStorage(AdvancedMode.key) private var advancedOn = false

    var body: some View {
        VStack(spacing: 0) {
            PageBar(title: "Advanced", back: back, escapeGoesBack: false)
            Picker("", selection: $tab) {
                Text("Node").tag("node")
                Text("Settings").tag("settings")
                Text("Key").tag("key")
            }
            .pickerStyle(.segmented)
            .labelsHidden()
            .frame(maxWidth: 320)
            .padding(.bottom, 10)
            Group {
                switch tab {
                case "settings": settingsTab()
                case "key": keyTab()
                default: nodeTab()
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .background(FipsNodeTheme.page)
        // Advanced turned off from inside (Settings or Details): back to Home.
        .onChange(of: advancedOn) { _, on in if !on { back() } }
    }
}
