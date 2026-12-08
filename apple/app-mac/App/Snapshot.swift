import SwiftUI
import AppKit

/// Dev screenshots without Screen Recording: `-snapshot <dir>` draws each tab
/// of the app's own window into <dir>/<tab>.png from inside the process, then
/// leaves the app running.
@MainActor
enum Snapshot {
    static func runIfAsked(app: MacAppModel) async {
        let args = ProcessInfo.processInfo.arguments
        guard let i = args.firstIndex(of: "-snapshot"), i + 1 < args.count else { return }
        // Sandboxed: a relative name lands in the app container's tmp.
        let dir = args[i + 1].hasPrefix("/") ? URL(fileURLWithPath: args[i + 1]) : FileManager.default.temporaryDirectory.appendingPathComponent(args[i + 1])
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let tabs = (args.firstIndex(of: "-tabs").flatMap { $0 + 1 < args.count ? args[$0 + 1] : nil } ?? "node,pair")
            .split(separator: ",").map(String.init)
        for t in tabs {
            UserDefaults.standard.set(t, forKey: "fipsNodeMac.tab")
            try? await Task.sleep(for: .seconds(4))
            guard let view = NSApp.windows.first(where: { $0.isVisible })?.contentView else { continue }
            guard let rep = view.bitmapImageRepForCachingDisplay(in: view.bounds) else { continue }
            view.cacheDisplay(in: view.bounds, to: rep)
            try? rep.representation(using: .png, properties: [:])?.write(to: dir.appendingPathComponent("\(t).png"))
        }
    }
}
