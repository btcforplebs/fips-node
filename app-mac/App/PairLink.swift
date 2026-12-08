import Foundation
import Darwin

/// The QR the phone scans in Advanced -> Add peer:
///
///     fips:npub1...?udp=192.168.1.20:41234&udp=192.168.1.21:41234&name=My%20Mac
///
/// Scheme `fips`, the path is the npub, one `udp=` per LAN address
/// (host:port), `name` optional. The phone turns it into one `peers:` entry
/// (npub, alias = name, addresses udp) kept on the phone only. Nothing here
/// goes to a relay.
enum PairLink {
    static func make(npub: String, port: Int, hosts: [String], name: String?) -> String {
        var c = URLComponents()
        c.scheme = "fips"
        c.path = npub
        var items = hosts.map { URLQueryItem(name: "udp", value: "\($0):\(port)") }
        if let name, !name.isEmpty { items.append(URLQueryItem(name: "name", value: name)) }
        c.queryItems = items.isEmpty ? nil : items
        return c.string ?? "fips:\(npub)"
    }

    /// Inverse of `make`, for the round-trip test and the phone side.
    static func parse(_ s: String) -> (npub: String, addrs: [String], name: String?)? {
        let t = s.trimmingCharacters(in: .whitespacesAndNewlines)
        if t.hasPrefix("npub1") { return (t, [], nil) }
        guard let c = URLComponents(string: t), c.scheme == "fips", c.path.hasPrefix("npub1") else { return nil }
        let q = c.queryItems ?? []
        return (c.path, q.filter { $0.name == "udp" }.compactMap(\.value), q.first { $0.name == "name" }?.value)
    }
}

/// This Mac's private IPv4 addresses on its LAN interfaces (Wi-Fi and
/// Ethernet), for the QR. VPN, bridge and loopback addresses are left out:
/// the phone dials these on the same Wi-Fi.
enum LANAddresses {
    static func current() -> [String] {
        var out: [(String, String)] = []
        var head: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&head) == 0, let first = head else { return [] }
        defer { freeifaddrs(head) }
        for p in sequence(first: first, next: { $0.pointee.ifa_next }) {
            let ifa = p.pointee
            guard let sa = ifa.ifa_addr, sa.pointee.sa_family == UInt8(AF_INET) else { continue }
            let flags = Int32(ifa.ifa_flags)
            guard flags & IFF_UP != 0, flags & IFF_RUNNING != 0, flags & IFF_LOOPBACK == 0 else { continue }
            let name = String(cString: ifa.ifa_name)
            guard name.hasPrefix("en") else { continue }
            var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            guard getnameinfo(sa, socklen_t(sa.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST) == 0 else { continue }
            let ip = String(cString: host)
            if isPrivate(ip) { out.append((name, ip)) }
        }
        // en0 (usually Wi-Fi) first, then the rest, no repeats.
        var seen = Set<String>()
        return out.sorted { ($0.0 == "en0" ? 0 : 1, $0.0) < ($1.0 == "en0" ? 0 : 1, $1.0) }
            .map(\.1).filter { seen.insert($0).inserted }
    }

    static func isPrivate(_ ip: String) -> Bool {
        let o = ip.split(separator: ".").compactMap { Int($0) }
        guard o.count == 4 else { return false }
        return o[0] == 10 || (o[0] == 172 && (16...31).contains(o[1])) || (o[0] == 192 && o[1] == 168)
    }
}
