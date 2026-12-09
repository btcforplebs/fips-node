import SwiftUI
import AppKit
import FipsNodeSettings

/// The menu bar panel, shown while the node is on: the switch, the peer
/// count, the iPhone QR, the window, Quit.
struct MenuBarPanel: View {
    @Bindable var app: MacAppModel
    @Environment(\.openWindow) private var openWindow
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 10) {
                Image(nsImage: FipsMark.image(points: 22)).renderingMode(.template)
                    .foregroundStyle(FipsNodeTheme.cyan)
                Text("FIPS Node").font(.headline).foregroundStyle(FipsNodeTheme.textPrimary)
                Spacer()
                Toggle("FIPS", isOn: Binding(get: { app.running }, set: { on in app.setRunning(on) }))
                    .toggleStyle(.switch).labelsHidden().tint(FipsNodeTheme.green)
                    .disabled(app.switching)
                    .accessibilityLabel("FIPS on")
            }
            .padding(.bottom, 8)
            HStack(spacing: 6) {
                Circle().fill(app.running ? FipsNodeTheme.green : FipsNodeTheme.textMuted).frame(width: 7, height: 7)
                Text(app.running ? MenuBarText.peers(app.peerCount) : "Off")
                    .font(.subheadline).foregroundStyle(FipsNodeTheme.textSecondary)
            }
            .padding(.bottom, 10)
            if let problem = app.switchProblem {
                Text(problem).font(.caption).foregroundStyle(FipsNodeTheme.amber).padding(.bottom, 8)
            }
            Divider().overlay(FipsNodeTheme.border)
            row("Show QR for iPhone", systemImage: "qrcode") { app.show(.pair, openWindow) }
            row("Open window", systemImage: "macwindow") { app.show(nil, openWindow) }
            Divider().overlay(FipsNodeTheme.border)
            row("Quit", systemImage: "power") { app.quit() }
        }
        .padding(14)
        .frame(width: 270)
        .background(FipsNodeTheme.panel)
        .preferredColorScheme(FipsNodeTheme.colorScheme)
    }

    private func row(_ title: String, systemImage: String, action: @escaping () -> Void) -> some View {
        Button {
            dismiss()
            action()
        } label: {
            Label(title, systemImage: systemImage)
                .foregroundStyle(FipsNodeTheme.textPrimary)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.vertical, 6)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .labelStyle(PanelRowLabel())
    }
}

private struct PanelRowLabel: LabelStyle {
    func makeBody(configuration: Configuration) -> some View {
        HStack(spacing: 10) {
            configuration.icon.foregroundStyle(FipsNodeTheme.cyan).frame(width: 18)
            configuration.title
        }
    }
}

/// Keeps the app alive in the menu bar after its window closes while the node
/// is on: the Dock icon goes away, and comes back with the window.
@MainActor
final class MacAppDelegate: NSObject, NSApplicationDelegate {
    /// Set by the app once its model exists.
    var isRunning: () -> Bool = { false }

    func applicationDidFinishLaunching(_ notification: Notification) {
        NotificationCenter.default.addObserver(forName: NSWindow.willCloseNotification, object: nil, queue: .main) { [weak self] note in
            guard let w = note.object as? NSWindow, (w.identifier?.rawValue ?? "").hasPrefix(MacAppModel.mainWindowID) else { return }
            MainActor.assumeIsolated {
                if self?.isRunning() == true { NSApp.setActivationPolicy(.accessory) }
            }
        }
    }

    /// Off and no window: nothing left to show, so quit. On: stay in the menu bar.
    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool {
        !isRunning()
    }
}
