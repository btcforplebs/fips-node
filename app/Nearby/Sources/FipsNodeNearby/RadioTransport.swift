import Foundation

/// The node's UDP instance for radio lanes (app/Radio, Bluetooth LE).
///
/// IPv6 only (`[::]:0`). The main instance binds IPv4 0.0.0.0 and the engine
/// picks an instance by address family, so the droplet and every IPv4 peer
/// are never dialed from this one. It can't be `[::1]`: the engine refuses a
/// loopback-bound UDP instance whenever any peer has a non-loopback address
/// (config/mod.rs, "cannot reach external peers"). Radio relays and dials
/// stay on [::1]; nothing about this socket is advertised (no Nostr advert,
/// not public, no LAN rendezvous). MTU
/// 1400: the engine's receive buffer is mtu + 100 on iOS, which takes the
/// 1500-byte packets Android's BLE radio may send (sits-android/Myco
/// `MESH_MTU_CAP`). The tunnel adds it to the YAML at start
/// (`RadioTransportYAML` in app/Shared); the user's config never shows it.
public enum RadioTransport {
    public static let instance = "radio"
    public static let bindAddr = "[::]:0"
    public static let mtu = 1400
    /// Name the main instance gets when the YAML had a single unnamed one.
    public static let mainInstance = "main"
}
