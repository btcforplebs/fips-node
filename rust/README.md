# fipsnode

A whole FIPS node as a static library, built for an iOS packet tunnel (the
"FIPS Node (beta)" app). The tunnel owns the TUN; this library is the node.

- **Start / stop** from a YAML string (the node config) and a mesh key.
- **Packets** go in with `FipsNodeSendPacket` and come out of a C callback.
- **Status** as JSON, never blocking (fine on the main thread).
- **Control pass-through**: the node's read-only `show_*` queries and `connect`.
- **Network changes**: `FipsNodeNetworkChanged` pokes the node's path check
  (call it from `NWPathMonitor`).
- **Log lines** go to a second C callback, because an extension has no terminal.

The C API is `include/fipsnode.h`, and each call is described there.

## Keys

The mesh key is the node's own. The app generates or imports it, and it is
**never a Nostr account key**. It is passed beside the config and never inside
it: a config with `node.identity.nsec` is refused. `FipsNodeNpub` and
`FipsNodeAddress` give the npub and the `fd…` tunnel address for a key
without starting anything.

## What it changes in your config

As little as it can:

- `node.control.enabled` is forced off. The control socket binds a unix
  socket the extension's sandbox cannot write, so the node would not start.
  Use `FipsNodeControl` instead.
- No system TUN is created, whatever `tun.*` says. The tunnel is the TUN.

Everything else (peers, transports, Nostr rendezvous, leaf-only, limits, DNS)
is used exactly as written. `FipsNodeValidateConfig` runs the same checks as
start, so the settings screen can reject a bad config before it saves it.

## Packet tunnel wiring (Swift sketch)

```swift
// Tunnel settings: address = FipsNodeAddress(nsec), prefix 128,
// route fd00::/8, MTU = status "mtu" (1280 or more).
FipsNodeStart(nsec, yaml, { ctx, pkt, len in
    let tunnel = Unmanaged<PacketTunnelProvider>.fromOpaque(ctx!).takeUnretainedValue()
    tunnel.packetFlow.writePackets([Data(bytes: pkt!, count: len)], withProtocols: [AF_INET6 as NSNumber])
}, Unmanaged.passUnretained(self).toOpaque(), &err)

func readLoop() {
    packetFlow.readPackets { packets, _ in
        for p in packets { p.withUnsafeBytes { _ = FipsNodeSendPacket($0.baseAddress, p.count) } }
        self.readLoop()
    }
}
```

`FipsNodeStart` blocks for up to about 30 s, so call it off the main thread.
`FipsNodeStop` waits for the node, and no callback runs after it returns.

## Build

```sh
./build_ios.sh          # device + simulator slices, plus build/ios/FipsNode.xcframework
./build_ios.sh device   # aarch64-apple-ios only
cargo test              # the tests run real nodes over loopback UDP on the Mac
```

The device slice is about 150 MB as an archive. A test C program that
links it for iOS 17 arm64 comes out at 27 MB, and it needs no extra
frameworks or `-l` flags.

The Rust toolchain is pinned in `rust-toolchain.toml` (1.94.1). The engine is
`btcforplebs/fips` at `22897aa7`, which is upstream jmcorgan/fips master
plus Nostr Vault's patches, the same pin NV ships. This library needs two of
those patches: D (the app-owned TUN builds on iOS) and B (the in-process
control handle). `tests/lock.rs` holds the pin.

## Tests

- `src/config.rs`: a key in the YAML is refused, control is forced off, a bad
  config is an error and never a silent default, and user settings survive.
- `tests/two_nodes.rs`: two real nodes on loopback. A packet sent into A comes
  out of B's callback and the reply comes back; `show_peers` sees the peer;
  commands outside the list are refused; non-IPv6 input is refused; an
  unknown destination gets an ICMPv6 answer; a restart keeps the npub.
- `tests/c_abi.rs`: the C ABI end to end, with its codes, strings and
  idempotent stop.
- `tests/header.rs`: the header and `c_api.rs` declare the same functions
  and codes.

## Where it came from

It is cut down from Nostr Vault's `fips-v2-android` (`node.rs`, `c_api.rs`,
`build_fips_ios.sh`). These parts were removed: the smoltcp TCP stack,
ingress and export, the strangers' door, the browser relay link, Nearby, and
the BLE radio. The plan is in `RESEARCH/NV_FIPS_060_MOVE_OUT_PLAN_2026_12_08.md`
§4-5 in the Buzz workspace.

## Not done here

- `.fips` DNS inside the tunnel (S5). The engine's responder binds `::1`. Set
  `dns.enabled: false` until S5 decides how the tunnel answers it.
- Nothing has run on a device yet. Memory use inside a packet tunnel is S0's
  question (Ted).
