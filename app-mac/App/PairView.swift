import SwiftUI
import CoreImage
import CoreImage.CIFilterBuiltins
import FipsNodeSettings

/// "Link your iPhone": the QR the phone's FIPS Node scans with Link a Device
/// on its Home. It holds the Mac's npub and its LAN address(es) with the
/// node's UDP port, and nothing else. It is shown here only; it never goes to
/// a relay. A page opened from Home (and from the menu bar's Show QR).
struct PairView: View {
    let npub: String?
    let port: Int?
    let running: Bool
    var back: () -> Void = {}
    /// Fixed for stills; nil reads this Mac's (and its name).
    var fixedHosts: [String]?
    var fixedName: String?
    @State private var liveHosts = LANAddresses.current()
    @State private var copied = false
    private let timer = Timer.publish(every: 5, on: .main, in: .common).autoconnect()

    private var hosts: [String] { fixedHosts ?? liveHosts }

    private var link: String? {
        guard let npub, let port else { return nil }
        return PairLink.make(npub: npub, port: port, hosts: hosts, name: fixedName ?? Host.current().localizedName)
    }

    var body: some View {
        Page("Link your iPhone", back: back) {
            if let link, let img = QR.image(link) {
                Panel {
                    Quiet("On the iPhone, open FIPS Node, tap Link a Device and scan this code. Both need to be on the same Wi-Fi.")
                    Image(decorative: img, scale: 1).interpolation(.none).resizable()
                        .frame(width: 240, height: 240).padding(14)
                        .background(.white, in: RoundedRectangle(cornerRadius: 14))
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 4)
                    Button {
                        NSPasteboard.general.clearContents()
                        NSPasteboard.general.setString(link, forType: .string)
                        copied = true
                        Task { try? await Task.sleep(for: .seconds(1.2)); copied = false }
                    } label: {
                        Label(copied ? "Copied" : "Copy link", systemImage: copied ? "checkmark" : "doc.on.doc")
                    }
                    .buttonStyle(FilledButtonStyle())
                }
                Panel("In the code") {
                    row("Node", npub.map(NodeFormat.short) ?? "")
                    row("On this Wi-Fi", hosts.isEmpty ? "No Wi-Fi or Ethernet address" : hosts.map { "\($0):\(port ?? 0)" }.joined(separator: ", "))
                    row("FIPS", running ? "On" : "Off: turn it on from Home so the phone can link")
                }
                Panel {
                    Quiet("This code stays on your screen. Your home address is never posted on relays.")
                }
            } else {
                Panel {
                    Quiet(npub == nil ? "Making the node key…" : "Set a fixed UDP port under Advanced › Settings.")
                }
            }
        }
        .onReceive(timer) { _ in
            guard fixedHosts == nil else { return }
            let now = LANAddresses.current()
            if now != liveHosts { liveHosts = now }
        }
    }

    private func row(_ k: String, _ v: String) -> some View {
        HStack(alignment: .top) {
            Text(k).font(.footnote).foregroundStyle(FipsNodeTheme.textSecondary).frame(width: 110, alignment: .leading)
            Text(v).font(.footnote).foregroundStyle(FipsNodeTheme.textPrimary).textSelection(.enabled)
            Spacer(minLength: 0)
        }
    }
}

enum QR {
    static func image(_ text: String) -> CGImage? {
        let f = CIFilter.qrCodeGenerator()
        f.message = Data(text.utf8)
        f.correctionLevel = "M"
        guard let out = f.outputImage?.transformed(by: CGAffineTransform(scaleX: 10, y: 10)) else { return nil }
        return CIContext().createCGImage(out, from: out.extent)
    }
}
