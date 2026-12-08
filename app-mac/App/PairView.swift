import SwiftUI
import CoreImage
import CoreImage.CIFilterBuiltins
import FipsNodeSettings

/// "Link your iPhone": the QR the phone's FIPS Node scans in Advanced ->
/// Add peer. It holds the Mac's npub and its LAN address(es) with the node's
/// UDP port, and nothing else. It is shown here only; it never goes to a relay.
struct PairView: View {
    let npub: String?
    let port: Int?
    let running: Bool
    @State private var hosts = LANAddresses.current()
    private let timer = Timer.publish(every: 5, on: .main, in: .common).autoconnect()

    private var link: String? {
        guard let npub, let port else { return nil }
        return PairLink.make(npub: npub, port: port, hosts: hosts, name: Host.current().localizedName)
    }

    var body: some View {
        ScrollView {
            VStack(spacing: 18) {
                FipsWordmark().frame(height: 28)
                Text("Link your iPhone").font(.title2.bold())
                Text("On the iPhone, open FIPS Node, turn on Advanced, then Add peer and scan this code. Both need to be on the same Wi-Fi.")
                    .multilineTextAlignment(.center).foregroundStyle(.secondary).frame(maxWidth: 420)
                if let link, let img = QR.image(link) {
                    Image(decorative: img, scale: 1).interpolation(.none).resizable()
                        .frame(width: 260, height: 260).padding(14)
                        .background(.white, in: RoundedRectangle(cornerRadius: 14))
                    VStack(alignment: .leading, spacing: 6) {
                        row("Node", npub.map { String($0.prefix(14)) + "…" + String($0.suffix(6)) } ?? "")
                        row("On this Wi-Fi", hosts.isEmpty ? "No Wi-Fi or Ethernet address" : hosts.map { "\($0):\(port ?? 0)" }.joined(separator: ", "))
                        row("FIPS", running ? "On" : "Off: turn it on in Node so the phone can link")
                    }
                    .font(.callout).padding(12).frame(maxWidth: 460, alignment: .leading)
                    .background(FipsNodeTheme.panel, in: RoundedRectangle(cornerRadius: 10))
                    Button("Copy link") {
                        NSPasteboard.general.clearContents()
                        NSPasteboard.general.setString(link, forType: .string)
                    }
                    Text("This code stays on your screen. Your home address is never posted on relays.")
                        .font(.footnote).foregroundStyle(.secondary)
                } else {
                    Text(npub == nil ? "Making the node key…" : "Set a fixed UDP port in Settings.")
                        .foregroundStyle(.secondary)
                }
            }
            .padding(28).frame(maxWidth: .infinity)
        }
        .background(FipsNodeTheme.page)
        .onReceive(timer) { _ in
            let now = LANAddresses.current()
            if now != hosts { hosts = now }
        }
    }

    private func row(_ k: String, _ v: String) -> some View {
        HStack(alignment: .top) {
            Text(k).foregroundStyle(.secondary).frame(width: 110, alignment: .leading)
            Text(v).textSelection(.enabled)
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
