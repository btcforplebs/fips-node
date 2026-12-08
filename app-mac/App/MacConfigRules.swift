import Foundation
import Yams

/// The rules a node config must keep on the home Mac, checked when Settings
/// saves and again before every start. Logen chose B: the Mac's IP (his home
/// IP) never goes out on relays. The phone learns the Mac from a QR instead
/// (PairView), so the Mac needs no Nostr at all:
///
/// - Nostr rendezvous off (`node.rendezvous.nostr.enabled: false`). With it
///   on, even `configured_only` + `advertise: false` would send the Mac's
///   candidates to its peers in DMs through relays. Off is the only setting
///   that keeps the home IP off relays;
/// - should it be turned back on later: `configured_only`, `advertise: false`,
///   `share_local_candidates: false`;
/// - nothing advertised on any transport (`advertise_on_nostr`, `advertise`,
///   `public` all off);
/// - UDP only, on a FIXED port (the QR carries it; port 0 would change it
///   every start and break the phone's saved peer);
/// - no key in the config; never damus or nos.lol;
/// - no router port mapping (UPnP, NAT-PMP, PCP): upstream a1ad22cd4 has none,
///   and any key naming one is refused, so a future upstream switch can't
///   open the home router or learn the public IP (Tod dbd1ba75).
///
/// Unlike the phone (app/App/ConfigRules.swift) the Mac is a full node, not
/// leaf-only.
enum MacConfigRules {
    static let bannedRelayHosts = ["damus.io", "nos.lol"]

    static func problem(_ yaml: String) -> String? {
        let lower = yaml.lowercased()
        if let host = bannedRelayHosts.first(where: { lower.contains($0) }) {
            return "This app does not use \(host). Remove it from the config."
        }
        if lower.range(of: #"nsec1[a-z0-9]{20,}"#, options: .regularExpression) != nil {
            return "A key does not belong in the config. The node key is under Key."
        }
        if lower.range(of: #"(upnp|nat[_-]?pmp|\bpcp\b|port[_-]?mapping|port[_-]?forward)"#, options: .regularExpression) != nil {
            return "This Mac never asks the router to open a port (UPnP, NAT-PMP, PCP). Remove that setting."
        }
        guard let root = (try? Yams.compose(yaml: yaml)) ?? nil else { return nil }

        let nostr = root["node"]?["rendezvous"]?["nostr"]
        if nostr?["enabled"]?.bool != false {
            return "The home Mac never talks to relays: keep node.rendezvous.nostr.enabled: false. The phone adds the Mac from its QR."
        }
        // Belt and braces, should someone flip enabled back on by hand.
        if let p = nostr?["policy"]?.string, p != "configured_only" {
            return "Keep node.rendezvous.nostr.policy: configured_only."
        }
        if nostr?["advertise"]?.bool == true {
            return "This Mac never posts where it is: keep node.rendezvous.nostr.advertise: false."
        }
        if nostr?["share_local_candidates"]?.bool == true {
            return "This Mac doesn't share its local addresses: keep share_local_candidates: false."
        }

        guard let transports = root["transports"]?.mapping else {
            return "Add transports.udp with a fixed bind_addr, such as \"0.0.0.0:41234\"."
        }
        for (k, _) in transports where k.string != "udp" {
            return "This app only uses UDP. Remove transports.\(k.string ?? "?") from the config."
        }
        guard let udp = root["transports"]?["udp"] else {
            return "Add transports.udp with a fixed bind_addr, such as \"0.0.0.0:41234\"."
        }
        if let m = udp.mapping, !m.isEmpty, m.values.allSatisfy({ $0.mapping != nil }) {
            return "Use one transports.udp (the QR carries one port)."
        }
        if udp["advertise_on_nostr"]?.bool == true || udp["advertise"]?.bool == true || udp["public"]?.bool == true {
            return "transports.udp: this Mac never posts its address. Turn advertise_on_nostr (and public) off."
        }
        guard let port = udpPort(root) else {
            return "transports.udp needs bind_addr with a fixed port, such as \"0.0.0.0:41234\"."
        }
        if port == 0 {
            return "Use a fixed port in transports.udp.bind_addr: the phone saves it from the QR."
        }
        return nil
    }

    /// The UDP port in transports.udp.bind_addr, or nil.
    static func udpPort(_ yaml: String) -> Int? {
        guard let root = (try? Yams.compose(yaml: yaml)) ?? nil else { return nil }
        return udpPort(root)
    }

    private static func udpPort(_ root: Node) -> Int? {
        guard let bind = root["transports"]?["udp"]?["bind_addr"]?.string else { return nil }
        return bind.split(separator: ":").last.flatMap { Int($0) }
    }
}
