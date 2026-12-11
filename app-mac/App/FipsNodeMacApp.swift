import SwiftUI
import AppKit
import os
import FipsNode
import FipsNodeStatus
import FipsNodeSettings
import FipsNodeKeys

@main
struct FipsNodeMacApp: App {
    @NSApplicationDelegateAdaptor(MacAppDelegate.self) private var delegate
    @State private var app = MacAppModel()
    var body: some Scene {
        // One window: closing it leaves the app in the menu bar
        // (MacAppDelegate); the menu bar panel opens it again.
        Window("FIPS Node (beta)", id: MacAppModel.mainWindowID) {
            MacRootView(app: app)
                .frame(minWidth: 520, minHeight: 640)
                .preferredColorScheme(FipsNodeTheme.colorScheme)
                .tint(FipsNodeTheme.cyan)
                .task { await Snapshot.runIfAsked(app: app) }
        }
        .defaultSize(width: 620, height: 820)
        // The menu bar icon: a light blue dot while the node is on, grey off.
        MenuBarExtra {
            MenuBarPanel(app: app)
        } label: {
            Image(nsImage: FipsMark.image(on: app.running))
        }
        .menuBarExtraStyle(.window)
    }
}

@MainActor
@Observable
final class MacAppModel {
    /// What Settings edits. Only a config that keeps MacConfigRules is saved
    /// and handed to the tunnel; otherwise `configProblem` says why.
    var yaml: String {
        didSet {
            guard yaml != oldValue else { return }
            if let store, yaml != store.yaml { try? store.replace(yaml: yaml) }
            configProblem = MacConfigRules.problem(yaml)
            guard configProblem == nil else { return }
            MacNodeConfig.save(yaml)
            savedYAML = yaml
            pushConfig()
        }
    }
    private(set) var savedYAML: String
    var configProblem: String?
    var keyProblem: String?
    /// The mesh key's npub (its own key, never an account key).
    private(set) var npub: String?
    var running = false
    /// Direct peers from show_peers while on; nil until it first answers.
    private(set) var peerCount: Int?
    /// A switch from the menu bar is in progress.
    private(set) var switching = false
    var switchProblem: String?
    static let mainWindowID = "main"

    /// The config as Peers edits it. Every edit comes back through `yaml`,
    /// so it is checked against MacConfigRules and saved there.
    @ObservationIgnored private(set) var store: ConfigStore!
    /// The running node as Home and Peers show it (polled while on screen).
    @ObservationIgnored private(set) var node: NodeModel!

    let keyStore = NodeKeyStore(accessGroup: FipsNodeShared.keyAccessGroup)
    static let log = Logger(subsystem: "com.havenapp.fipsnode.mac", category: "app")
    @ObservationIgnored private(set) var source: TunnelSource!
    @ObservationIgnored private var pushTask: Task<Void, Never>?

    init() {
        AdvancedMode.migrate() // one Advanced switch for settings, status and the Key tab
        let d = UserDefaults.standard
        d.removeObject(forKey: "fipsNodeMac.tab") // the old tab bar; pages now (MacPage)
        // A Mac that already ran FIPS has said yes to the VPN prompt: no card.
        if d.object(forKey: SetupStep.doneKey) == nil, d.object(forKey: MacNodeConfig.defaultsKey) != nil {
            d.set(true, forKey: SetupStep.doneKey)
        }
        let start = MacNodeConfig.loadOrCreate()
        yaml = start
        savedYAML = start
        configProblem = MacConfigRules.problem(start)
        source = TunnelSource(yaml: { [weak self] in self?.savedYAML ?? start })
        // The profile may hold an older YAML than the one saved: hand it over.
        if configProblem == nil { Task { [source] in await source?.configChanged() } }
        let store = ConfigStore(yaml: start)
        self.store = store
        store.onChange = { [weak self] in self?.yaml = $0 }
        node = NodeModel(source: { [weak self] in self?.source }, engine: { [weak self] in self?.source })
        ensureKey()
        Task { await self.pollRunning() }
        // Dev: `-autostart YES` turns FIPS on at launch, like the switch.
        if UserDefaults.standard.bool(forKey: "autostart") {
            Task {
                do { try await self.source.setRunning(true) }
                catch { Self.log.error("autostart: \(error.localizedDescription, privacy: .public)") }
            }
        }
    }

    var port: Int? { MacConfigRules.udpPort(savedYAML) }

    /// No set-up: the node key is made silently on first run.
    func ensureKey() {
        do {
            let k = try keyStore.loadOrGenerate()
            npub = Self.npub(for: k)
            keyProblem = nil
        } catch { keyProblem = error.localizedDescription }
    }

    private func pollRunning() async {
        while true {
            if let d = try? await source.nodeStatusJSON(),
               let o = try? JSONSerialization.jsonObject(with: d) as? [String: Any] {
                running = o["running"] as? Bool ?? false
            }
            if running, let d = try? await source.control("show_peers"), let n = MenuBarText.peerCount(d) {
                peerCount = n
            } else if !running {
                peerCount = nil
            }
            try? await Task.sleep(for: .seconds(3))
        }
    }

    /// The menu bar switch: same path as the window's switch.
    func setRunning(_ on: Bool) {
        guard !switching else { return }
        switching = true
        switchProblem = nil
        Task {
            do {
                try await source.setRunning(on)
                running = on
                if !on { peerCount = nil }
            } catch { switchProblem = error.localizedDescription }
            switching = false
        }
    }

    /// Bring the window back (on `page`, if given) and the app to the front.
    func show(_ page: MacPage?, _ openWindow: OpenWindowAction) {
        if let page { UserDefaults.standard.set(page.rawValue, forKey: MacPage.key) }
        NSApp.setActivationPolicy(.regular)
        openWindow(id: Self.mainWindowID)
        NSApp.activate(ignoringOtherApps: true)
    }

    /// Quit turns the node off first, so FIPS is never left running with no
    /// menu bar icon to show it.
    func quit() {
        Task {
            if running { try? await source.setRunning(false) }
            NSApp.terminate(nil)
        }
    }

    private func pushConfig() {
        pushTask?.cancel()
        pushTask = Task { [source] in
            try? await Task.sleep(for: .milliseconds(800))
            guard !Task.isCancelled else { return }
            await source?.configChanged()
        }
    }

    static func npub(for key: NodeKey) -> String? {
        key.withEngineNsec { nsec in
            guard let p = FipsNodeNpub(nsec) else { return nil }
            defer { FipsNodeFreeString(p) }
            return String(cString: p)
        }
    }
}

/// The window: Home, or one page opened from it (MacPage), after the
/// iPhone's layout (fips-android's). The problems banner sits on Home.
struct MacRootView: View {
    @Bindable var app: MacAppModel
    @AppStorage(MacPage.key) private var page: MacPage = .home
    @AppStorage(AdvancedMode.key) private var advancedOn = false // the one switch, shared with Settings and Node

    var body: some View {
        let home = { page = .home }
        Group {
            switch advancedOn || page != .advanced ? page : .home {
            case .home:
                MacHome(node: app.node, store: app.store, port: app.port,
                        banner: app.configProblem.map { "Not saved: \($0)" } ?? app.keyProblem.map { "Node key: \($0)" },
                        page: $page)
            case .peers:
                PeersPage(node: app.node, store: app.store, back: home, configProblem: app.configProblem, onLink: nil)
            case .ways:
                MacWaysPage(model: WaysModel(source: app.source), yaml: app.savedYAML, port: app.port,
                            hosts: LANAddresses.current(), back: home)
            case .pair:
                PairView(npub: app.npub, port: app.port, running: app.running, back: home)
            case .advanced:
                MacAdvancedPage(back: home) {
                    FipsNodeStatusRoot(source: app.source, detailsOnly: true)
                } settingsTab: {
                    FipsNodeSettingsView(yaml: $app.yaml, validator: MacEngineValidator())
                } keyTab: {
                    NodeKeyView(
                        store: app.keyStore,
                        style: NodeKeyStyle(background: FipsNodeTheme.page, panel: FipsNodeTheme.panel,
                                            accent: FipsNodeTheme.cyan, danger: FipsNodeTheme.red),
                        npubFor: MacAppModel.npub(for:),
                        onChange: { [app] in
                            app.ensureKey()
                            Task { await app.source?.restartIfRunning() }
                        }
                    )
                }
            }
        }
        .background(FipsNodeTheme.page)
        .onAppear { app.node.start() }
        .onDisappear { app.node.stop() }
    }
}

extension TunnelSource: FipsNodeEngine {}
