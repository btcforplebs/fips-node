import SwiftUI
import UIKit
import FipsNodeSettings

/// "What is stopping this lane", after fips-android's radio warnings
/// (`Requirement.Setting` in `BleLane.requirements`): one plain line and what
/// to tap, shown on Ways to connect under the lane it blocks. Only for a lane
/// whose switch is on: a lane the user turned off isn't blocked.
enum LaneBlocker: String, Equatable, CaseIterable {
    case bluetoothOff, bluetoothNotAllowed, localNetworkDenied

    /// The lane this blocks.
    var way: Way {
        switch self {
        case .bluetoothOff, .bluetoothNotAllowed: return .bluetooth
        case .localNetworkDenied: return .lan
        }
    }

    var text: String {
        switch self {
        case .bluetoothOff: return "Bluetooth is off, so this lane can't find phones."
        case .bluetoothNotAllowed: return "FIPS Node isn't allowed to use Bluetooth."
        case .localNetworkDenied: return "FIPS Node isn't allowed on the local network, so it can't find neighbours."
        }
    }

    /// What to tap to clear it.
    var fix: String {
        switch self {
        case .bluetoothOff: return "Turn on Bluetooth in Control Center or Settings > Bluetooth."
        case .bluetoothNotAllowed: return "Tap Open Settings, then turn on Bluetooth."
        case .localNetworkDenied: return "Tap Open Settings, then turn on Local Network."
        }
    }

    /// The app's own Settings page holds the switch for the permission ones;
    /// iOS gives apps no link to the Bluetooth radio itself.
    var opensSettings: Bool { self != .bluetoothOff }

    /// The Bluetooth lane from BLELane's state name ("on", "off",
    /// "unauthorized", "unsupported", "resetting", "unknown").
    static func bluetooth(on: Bool, state: String) -> LaneBlocker? {
        guard on else { return nil }
        switch state {
        case "off": return .bluetoothOff
        case "unauthorized": return .bluetoothNotAllowed
        default: return nil
        }
    }

    /// The LAN lane from the app's Local Network check.
    static func lan(on: Bool, localNetworkDenied: Bool) -> LaneBlocker? {
        on && localNetworkDenied ? .localNetworkDenied : nil
    }

    #if DEBUG
    /// `-laneBlockerDemo bluetoothNotAllowed,localNetworkDenied` (Debug only):
    /// show those cards, for simulator stills (the simulator has neither block).
    static var demo: Set<LaneBlocker> {
        let raw = UserDefaults.standard.string(forKey: "laneBlockerDemo") ?? ""
        return Set(raw.split(separator: ",").compactMap { LaneBlocker(rawValue: String($0)) })
    }
    #endif
}

/// The card itself, under the lane's row.
struct LaneBlockerCard: View {
    let blocker: LaneBlocker

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: "exclamationmark.triangle.fill")
                .foregroundStyle(.orange)
                .frame(width: 28)
            VStack(alignment: .leading, spacing: 4) {
                Text(blocker.text)
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(FipsNodeTheme.textPrimary)
                Text(blocker.fix)
                    .font(.footnote)
                    .foregroundStyle(FipsNodeTheme.textSecondary)
                if blocker.opensSettings {
                    Button("Open Settings") {
                        if let url = URL(string: UIApplication.openSettingsURLString) {
                            UIApplication.shared.open(url)
                        }
                    }
                    .font(.footnote.weight(.semibold))
                    .tint(FipsNodeTheme.cyan)
                    .buttonStyle(.borderless)
                    .padding(.top, 2)
                }
            }
            Spacer(minLength: 0)
        }
        .padding(.vertical, 4)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(blocker.opensSettings ? .isButton : [])
    }
}
