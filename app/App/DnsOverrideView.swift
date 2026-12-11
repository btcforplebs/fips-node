import SwiftUI

/// Advanced > DNS: the DNS override servers ([DnsOverride]). Saving restarts a running
/// tunnel, which reads them at start.
struct DnsOverrideView: View {
    var restart: () async -> Void
    @State private var saved = DnsOverride.saved()
    @State private var text = DnsOverride.saved().joined(separator: "\n")

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextEditor(text: $text)
                        .font(.system(.footnote, design: .monospaced))
                        .frame(minHeight: 88)
                        .autocorrectionDisabled()
                        .textInputAutocapitalization(.never)
                    if DnsOverride.parse(text) != saved {
                        Button("Save") {
                            saved = DnsOverride.parse(text)
                            DnsOverride.save(saved)
                            text = saved.joined(separator: "\n")
                            Task { await restart() }
                        }
                    }
                } header: {
                    Text("npub1…, one per line")
                } footer: {
                    Text("Send every lookup to resolvers on the mesh. If none of them answers, the lookup fails: "
                         + "it never goes to the network's DNS instead while FIPS Node is on.")
                }
                Section {
                    Text(saved.isEmpty ? "DNS: the network's resolvers."
                         : "DNS: \(saved.count) server\(saved.count == 1 ? "" : "s"), nothing else (fails closed).")
                        .foregroundStyle(.secondary)
                }
            }
            .navigationTitle("DNS override")
        }
    }
}
