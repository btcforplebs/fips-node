import AVFoundation
import SwiftUI
import UIKit
import FipsNodeSettings

/// Link a Device: scan the QR another FIPS node shows, or paste its
/// `fips:npub…?udp=…&name=…` link or a bare npub. Parsing is local
/// (PeerLink); nothing is fetched or posted. The app's own copy of the
/// settings package's Scan or Paste sheet (internal there), on the new pages'
/// look.
// Mirrors Tory's internal AddPeerByLinkSheet (fips-node-settings-tory); merge the two later.
struct LinkDeviceSheet: View {
    let store: ConfigStore
    @Environment(\.dismiss) private var dismiss
    @State private var text = ""
    @State private var scanning = false

    private var result: Result<PeerLink, PeerLink.ParseError>? {
        guard !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        do { return .success(try PeerLink.parse(text)) }
        catch let e as PeerLink.ParseError { return .failure(e) }
        catch { return .failure(.notAPeerLink) }
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    Panel("Scan") {
                        if scanning {
                            QRScanner { code in text = code; scanning = false }
                                .frame(height: 260)
                                .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                            Button("Stop scanning") { scanning = false }
                                .foregroundStyle(FipsNodeTheme.cyan).frame(maxWidth: .infinity, minHeight: 40)
                        } else {
                            Button { scanning = true } label: {
                                Label("Scan QR code", systemImage: "qrcode.viewfinder")
                            }
                            .buttonStyle(FilledButtonStyle())
                            Quiet("On the other device, open FIPS Node and show its QR code.")
                        }
                    }
                    Panel("Or paste") {
                        TextField("fips:npub1… or npub1…", text: $text, axis: .vertical)
                            .font(FipsNodeTheme.mono(.footnote))
                            .lineLimit(3...6)
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                            .padding(12)
                            .overlay(RoundedRectangle(cornerRadius: 8).strokeBorder(FipsNodeTheme.border, lineWidth: 1))
                            .accessibilityLabel("Link or npub")
                        PasteButton(payloadType: String.self) { strings in
                            if let first = strings.first { text = first }
                        }
                        .tint(FipsNodeTheme.cyan)
                    }
                    switch result {
                    case let .success(link):
                        Panel(isUpdate(link) ? "Updates a peer you have" : "New peer") {
                            LabeledContent("Name", value: link.name ?? "None")
                            LabeledContent("npub") {
                                Text(NodeFormat.short(link.npub)).font(FipsNodeTheme.mono(.caption))
                            }
                            if link.udp.isEmpty {
                                LabeledContent("Address", value: "Found through Nostr")
                            } else {
                                ForEach(link.udp, id: \.self) { a in
                                    LabeledContent("Address") { Text(a).font(FipsNodeTheme.mono(.callout)) }
                                }
                            }
                            Button(isUpdate(link) ? "Update" : "Add", action: add).buttonStyle(FilledButtonStyle())
                        }
                    case let .failure(error):
                        Panel {
                            Label(error.localizedDescription, systemImage: "xmark.octagon.fill")
                                .font(.subheadline).foregroundStyle(FipsNodeTheme.red)
                        }
                    case nil:
                        EmptyView()
                    }
                }
                .padding(12)
            }
            .background(FipsNodeTheme.page.ignoresSafeArea())
            .navigationTitle("Link a Device")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
            }
        }
        .preferredColorScheme(FipsNodeTheme.colorScheme)
        .tint(FipsNodeTheme.cyan)
    }

    private func isUpdate(_ link: PeerLink) -> Bool {
        store.peers.contains { $0.npub.lowercased() == link.npub }
    }

    private func add() {
        guard case let .success(link) = result else { return }
        store.setPeers(link.merged(into: store.peers))
        dismiss()
    }
}

/// A camera view that reports the first QR code it reads. Without camera
/// access it says so; paste still works.
private struct QRScanner: UIViewControllerRepresentable {
    let onCode: (String) -> Void

    func makeUIViewController(context: Context) -> Controller {
        let c = Controller()
        c.onCode = onCode
        return c
    }

    func updateUIViewController(_ c: Controller, context: Context) {}

    final class Controller: UIViewController, AVCaptureMetadataOutputObjectsDelegate {
        var onCode: ((String) -> Void)?
        private let session = AVCaptureSession()
        private var preview: AVCaptureVideoPreviewLayer?
        private var reported = false

        override func viewDidLoad() {
            super.viewDidLoad()
            view.backgroundColor = .black
            switch AVCaptureDevice.authorizationStatus(for: .video) {
            case .authorized: configure()
            case .notDetermined:
                AVCaptureDevice.requestAccess(for: .video) { ok in
                    DispatchQueue.main.async { ok ? self.configure() : self.showMessage() }
                }
            default: showMessage()
            }
        }

        private func configure() {
            guard let device = AVCaptureDevice.default(for: .video),
                  let input = try? AVCaptureDeviceInput(device: device),
                  session.canAddInput(input) else { return showMessage() }
            session.addInput(input)
            let output = AVCaptureMetadataOutput()
            guard session.canAddOutput(output) else { return showMessage() }
            session.addOutput(output)
            output.setMetadataObjectsDelegate(self, queue: .main)
            output.metadataObjectTypes = [.qr]
            let layer = AVCaptureVideoPreviewLayer(session: session)
            layer.videoGravity = .resizeAspectFill
            view.layer.addSublayer(layer)
            preview = layer
            let s = session
            DispatchQueue.global(qos: .userInitiated).async { s.startRunning() }
        }

        private func showMessage() {
            let label = UILabel()
            label.text = "Camera is off for this app. Turn it on in Settings, or paste the link below."
            label.textColor = .secondaryLabel
            label.numberOfLines = 0
            label.textAlignment = .center
            label.font = .preferredFont(forTextStyle: .callout)
            label.translatesAutoresizingMaskIntoConstraints = false
            view.addSubview(label)
            NSLayoutConstraint.activate([
                label.centerYAnchor.constraint(equalTo: view.centerYAnchor),
                label.leadingAnchor.constraint(equalTo: view.leadingAnchor, constant: 20),
                label.trailingAnchor.constraint(equalTo: view.trailingAnchor, constant: -20),
            ])
        }

        override func viewDidLayoutSubviews() {
            super.viewDidLayoutSubviews()
            preview?.frame = view.bounds
        }

        override func viewWillDisappear(_ animated: Bool) {
            super.viewWillDisappear(animated)
            let s = session
            DispatchQueue.global(qos: .userInitiated).async { if s.isRunning { s.stopRunning() } }
        }

        func metadataOutput(_ output: AVCaptureMetadataOutput, didOutput objects: [AVMetadataObject],
                            from connection: AVCaptureConnection) {
            guard !reported,
                  let code = (objects.first as? AVMetadataMachineReadableCodeObject)?.stringValue else { return }
            reported = true
            UINotificationFeedbackGenerator().notificationOccurred(.success)
            onCode?(code)
        }
    }
}
