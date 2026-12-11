import SwiftUI
import FipsNodeStatus
import FipsNodeSettings
import FipsNodeNearby

/// Home, after fips-android's HomeScreen: one big switch over the mesh. Under
/// it, the node's state, the numbers it reports (a number it has not given is
/// left out, never shown as 0), who this node is, then the pages.
/// Kept from the iPhone app: Link a Device. Node, Settings, Key and DNS sit
/// behind the gear in the top bar, out of sight the way Android keeps them;
/// under the pages, the apps that use this node (Android's Apps screen).
struct NodeHome: View {
    @Bindable var app: AppModel
    let node: NodeModel
    let store: ConfigStore
    @State private var path: [HomePage] = []
    @State private var linking = false
    @State private var showingAdvanced = false
    @State private var setup: [SetupStep]?
    @State private var setupTotal = 0
    @State private var scrollToApps = false
    @State private var bridgeApps = BridgeAppsModel()
    private static let appsAnchor = "apps"
    @AppStorage(SetupStep.doneKey) private var setupDone = false

    enum HomePage: Hashable { case peers, ways }
    @MainActor private static var openedForStills = false

    var body: some View {
        NavigationStack(path: $path) {
            VStack(spacing: 0) {
                TopBar { showingAdvanced = true }
                ScrollViewReader { scroll in
                ScrollView {
                    VStack(spacing: 0) {
                        if let banner { Banner(text: banner).padding(.bottom, 12) }
                        PowerRing(on: node.shownOn, changing: node.changing, stopping: node.turningOff) { toggle() }
                            .frame(maxWidth: .infinity)
                            .frame(height: 264)
                            // In the background so its fixed size never widens the column.
                            .background {
                                MeshBackground(linked: node.running && node.linked > 0, centerY: 0.5)
                                    .frame(width: 420, height: 320)
                                    .animation(.easeInOut(duration: 0.6), value: node.running && node.linked > 0)
                            }

                        Text(title)
                            .font(.title2.weight(.semibold)).foregroundStyle(FipsNodeTheme.textPrimary)
                            .padding(.top, 18)
                            .contentTransition(.opacity)
                            .accessibilityIdentifier("statusLine")
                        if let subtitle {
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
                            Button { linking = true } label: {
                                Label("Link a Device", systemImage: "qrcode.viewfinder")
                            }
                            .buttonStyle(FilledButtonStyle())
                            .accessibilityIdentifier("linkDevice")
                            LinkRow(label: "Peers", hint: peersHint) { path.append(.peers) }
                                .accessibilityIdentifier("peersRow")
                            LinkRow(label: "Ways to connect", hint: waysHint) { path.append(.ways) }
                                .accessibilityIdentifier("waysRow")
                        }

                        Spacer().frame(height: 22)
                        AppsPanel(apps: bridgeApps.apps).id(Self.appsAnchor)
                    }
                    .padding(.horizontal, 20)
                    .padding(.top, node.running ? 0 : 20)
                    .padding(.bottom, 16)
                    .frame(maxWidth: 560)
                    .frame(maxWidth: .infinity)
                    .animation(.easeInOut(duration: 0.25), value: node.running)
                }
                .onChange(of: scrollToApps) { _, go in
                    if go { withAnimation { scroll.scrollTo(Self.appsAnchor, anchor: .bottom) } }
                }
                }
            }
            .background(FipsNodeTheme.page.ignoresSafeArea())
            .toolbar(.hidden, for: .navigationBar)
            .navigationDestination(for: HomePage.self) { page in
                switch page {
                case .peers:
                    PeersPage(node: node, store: store, onLink: { linking = true })
                case .ways:
                    WaysToConnectView(nearby: app.nearby, bluetooth: app.bluetooth,
                                      model: WaysModel(source: app.waysSource), yaml: app.savedYAML)
                }
            }
        }
        .sheet(isPresented: $linking) {
            LinkDeviceSheet(store: store)
        }
        .fullScreenCover(isPresented: $showingAdvanced) {
            AdvancedScreens { AdvancedTabs(app: app) }
        }
        .overlay {
            if let step = setup?.first {
                SetupCard(step: step, index: setupTotal - (setup?.count ?? 0), count: setupTotal,
                          onAllow: { allow(step) }, onSkip: { nextStep() })
            }
        }
        // Started outside the ring (iOS Settings, on-demand): the cards have
        // nothing left to ask first, so ask Local Network now (Tron L3).
        .onChange(of: node.running) { _, running in
            if running, !setupDone { setupDone = true; app.nearby.askPermissionIfLANOn() }
        }
        .onAppear { node.start() }
        // Who has said hello on the bridge, while the node runs.
        .task(id: node.running) {
            while node.running, !Task.isCancelled {
                await bridgeApps.read(app.waysSource)
                try? await Task.sleep(for: .seconds(5))
            }
        }
        // After the first layout: a path set in the stack's first onAppear can
        // be dropped before the stack is up.
        .task {
            try? await Task.sleep(for: .milliseconds(400))
            openForStills()
        }
        .onDisappear { node.stop() }
    }

    // MARK: Text

    private var title: String {
        if node.busy { return node.turningOff ? "Turning off…" : "Turning on…" }
        return node.running ? "FIPS is on" : "FIPS is off"
    }

    private var subtitle: String? {
        if node.busy { return nil }
        if !node.running { return "Tap to join the mesh" }
        if node.linked == 0 && store.peers.isEmpty { return "Looking for nodes on this Wi-Fi" }
        if node.linked == 0 { return "Looking for peers" }
        return nil
    }

    private var banner: String? {
        if let p = app.configProblem { return "Not saved: \(p)" }
        if let p = app.keyProblem { return "Node key: \(p)" }
        return nil
    }

    private var peersHint: String {
        if node.running { return "\(node.linked) linked" }
        let n = store.peers.count
        return n > 0 ? "\(n) added" : "Add a peer"
    }

    private var waysHint: String {
        var on: [String] = []
        if app.nearby.lan { on.append("LAN") }
        if app.bluetooth.on { on.append("Bluetooth") }
        let text = on.isEmpty ? "Internet only" : on.count == 2 ? "All on" : on.joined(separator: ", ")
        let needs = LaneBlocker.lan(on: app.nearby.lan, localNetworkDenied: app.nearby.localNetworkDenied) != nil
            || LaneBlocker.bluetooth(on: app.bluetooth.on, state: app.bluetooth.status.bluetooth) != nil
        return needs ? "\(text) · needs attention" : text
    }

    private var stats: [StatsStrip.Stat] {
        var out = [StatsStrip.Stat(label: "Peers", value: "\(node.linked)")]
        if let up = node.uptimeS { out.append(.init(label: "Up", value: NodeFormat.duration(up))) }
        if let best = PeerPaths.bestRTT(node.peers) { out.append(.init(label: "Best ping", value: NodeFormat.ms(best))) }
        return out
    }

    // MARK: The switch and the first start

    private func toggle() {
        if node.shownOn { Task { await node.set(false) }; return }
        if !setupDone {
            let steps = SetupStep.steps(lanOn: app.nearby.lan)
            setupTotal = steps.count
            setup = steps
            return
        }
        Task { await node.set(true) }
    }

    private func allow(_ step: SetupStep) {
        switch step {
        case .localNetwork: app.nearby.askPermissionIfLANOn()
        case .vpn: break // the start below brings iOS's VPN prompt
        }
        nextStep()
    }

    /// Past one card (allowed or skipped): the next, or the start.
    private func nextStep() {
        let rest = Array((setup ?? []).dropFirst())
        if !rest.isEmpty { setup = rest; return }
        setup = nil
        setupDone = true
        Task { await node.set(true) }
    }

    /// Debug stills: `-fipsNode.openPage peers|ways|apps|link|advanced|setup`.
    /// Launch arguments only reach a NEW process: on a device, launch with
    /// `devicectl device process launch --terminate-existing …`, or a FIPS
    /// Node already running just comes to the front on Home. Once per process.
    private func openForStills() {
        #if DEBUG
        guard !Self.openedForStills else { return }
        Self.openedForStills = true
        switch UserDefaults.standard.string(forKey: "fipsNode.openPage") {
        case "peers"?: path = [.peers]
        case "ways"?: path = [.ways]
        case "apps"?: scrollToApps = true
        case "link"?: linking = true
        case "advanced"?: showingAdvanced = true
        case "setup"?:
            let steps = SetupStep.steps(lanOn: app.nearby.lan)
            let skip = UserDefaults.standard.integer(forKey: "fipsNode.setupStep")
            setupTotal = steps.count
            setup = Array(steps.dropFirst(min(skip, steps.count - 1)))
        default: break
        }
        #endif
    }
}

/// "Apps using this node", iPhone and iPad only (the Mac app has no bridge
/// list): the tunnel's list for this run, merged into the saved book.
@MainActor
@Observable
final class BridgeAppsModel {
    private(set) var apps = BridgeAppBook.merge(BridgeAppBook.load(), [])

    func read(_ source: (any StatusSource)?) async {
        guard let source, let raw = try? await source.control(BridgeAppBook.command),
              let seen = BridgeAppBook.parse(raw) else { return }
        let merged = BridgeAppBook.merge(apps, seen)
        if merged != apps { apps = merged; BridgeAppBook.save(merged) }
    }
}

/// Home's top bar: the name on the left, the small gear to the screens most
/// people never need (Node, Settings, Key, DNS) on the right.
private struct TopBar: View {
    let openGear: () -> Void
    var body: some View {
        HStack {
            Text("FIPS Node").font(.title3.weight(.semibold)).foregroundStyle(FipsNodeTheme.textPrimary)
                .accessibilityAddTraits(.isHeader)
            Spacer(minLength: 0)
            Button(action: openGear) {
                Image(systemName: "gearshape").font(.title3)
                    .foregroundStyle(FipsNodeTheme.textSecondary)
                    .frame(width: 44, height: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel("Node, Settings, Key and DNS")
            .accessibilityIdentifier("gear")
        }
        .padding(.leading, 20).padding(.trailing, 8)
        .frame(height: 52)
    }
}

/// "Apps using this node", after fips-android's Apps screen: each app that
/// has talked to the bridge port (127.0.0.1:4240), by the name it gave, with
/// when it was first and last seen.
struct AppsPanel: View {
    let apps: [BridgeApp]

    var body: some View {
        Panel("Apps using this node") {
            if apps.isEmpty {
                Quiet("No apps yet")
            } else {
                ForEach(Array(apps.enumerated()), id: \.element.name) { i, a in
                    if i > 0 { Divider().overlay(FipsNodeTheme.border) }
                    VStack(alignment: .leading, spacing: 2) {
                        Text(a.name.isEmpty ? "Unnamed app" : a.name)
                            .font(.subheadline).foregroundStyle(FipsNodeTheme.textPrimary).lineLimit(1)
                        Text("First seen \(Self.when(a.firstSeen)) · last seen \(Self.when(a.lastSeen))")
                            .font(.caption).foregroundStyle(FipsNodeTheme.textSecondary)
                    }
                    .accessibilityElement(children: .combine)
                }
                Quiet("Each app names itself; FIPS Node can't check the name.")
            }
        }
        .accessibilityIdentifier("appsPanel")
    }

    static func when(_ t: Double, now: Date = Date()) -> String {
        let d = Date(timeIntervalSince1970: t)
        if now.timeIntervalSince(d) < 60 { return "just now" }
        let f = RelativeDateTimeFormatter()
        f.unitsStyle = .abbreviated
        return f.localizedString(for: d, relativeTo: now)
    }
}

/// The screens behind Home's gear, full screen with a Done bar.
struct AdvancedScreens<Content: View>: View {
    @ViewBuilder let content: () -> Content
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Text("Node, Settings and Key").font(.headline)
                Spacer()
                Button("Done") { dismiss() }.fontWeight(.semibold)
            }
            .padding(.horizontal, 20).padding(.vertical, 12)
            .background(FipsNodeTheme.page)
            content()
        }
        .background(FipsNodeTheme.page.ignoresSafeArea())
        .preferredColorScheme(FipsNodeTheme.colorScheme)
        .tint(FipsNodeTheme.cyan)
    }
}
