import Foundation

/// What the app and the tunnel extension agree on.
enum FipsNodeShared {
    static let tunnelBundle = "com.havenapp.fipsnode.tunnel"
    /// Keychain access group both targets list (team prefix included). The
    /// node key lives here; App Groups can't be made through the ASC API, and
    /// the YAML travels in the VPN profile's providerConfiguration instead.
    static let keyAccessGroup = "525WQ48Y72.com.havenapp.fipsnode.shared"
    /// providerConfiguration key holding the node YAML.
    static let yamlKey = "yaml"
}

/// One app -> tunnel request over sendProviderMessage. The answer is the
/// raw bytes the fipsnode lib gave (JSON or log text), or a JSON
/// `{"error": "..."}` when it failed.
struct TunnelRequest: Codable {
    enum Kind: String, Codable { case status, control, log, memory }
    var kind: Kind
    var command: String? = nil
    var maxLines: Int? = nil
}

struct TunnelErrorReply: Codable { var error: String }
