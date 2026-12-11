import Foundation
import NetworkExtension

/// The tunnel's network settings, built from the engine's status JSON. Both
/// the iOS and the Mac tunnel use this.
enum TunnelNetworkSettings {
    /// The utun MTU is always 1280, the IPv6 minimum. The engine's status
    /// `mtu` is the node's effective IPv6 MTU, which can drop below 1280
    /// (e.g. 1203). IPv6 forbids a link below 1280, so we never copy it
    /// onto the interface. The engine clamps TCP MSS for the smaller path.
    static let mtu = 1280

    /// `dns`: answer .fips names in the tunnel (iOS and Mac). Only when the
    /// node serves them (`dns_server` in its status, absent with `dns.enabled: false`).
    ///
    /// `dnsOverride`: the DNS servers' mesh addresses ([DnsOverride]), `nil` when
    /// none is set. Set, they are the only DNS servers, for every domain, so
    /// nothing is asked of the network's resolvers; none valid leaves only
    /// the node's own resolver, which answers nothing but `.fips`.
    static func make(status st: [String: Any], dns: Bool, dnsOverride: [String]? = nil) -> NEPacketTunnelNetworkSettings {
        let address = st["address"] as? String ?? "fd00::1"
        let settings = NEPacketTunnelNetworkSettings(tunnelRemoteAddress: "127.0.0.1")
        let v6 = NEIPv6Settings(addresses: [address], networkPrefixLengths: [128])
        v6.includedRoutes = [NEIPv6Route(destinationAddress: "fd00::", networkPrefixLength: 8)]
        settings.ipv6Settings = v6
        settings.mtu = NSNumber(value: mtu)
        // .fips names (Tidy, tidy/dns 6bd4b57): the node answers DNS for
        // the "fips" domain only, inside the tunnel; absent when dns is off.
        if let servers = dnsOverride {
            let dns = NEDNSSettings(servers: servers.isEmpty ? [st["dns_server"] as? String ?? "fd00::53"] : servers)
            dns.matchDomains = [""]
            settings.dnsSettings = dns
        } else if dns, let server = st["dns_server"] as? String {
            let dns = NEDNSSettings(servers: [server])
            dns.matchDomains = ["fips"]
            dns.matchDomainsNoSearch = true
            settings.dnsSettings = dns
        }
        return settings
    }
}
