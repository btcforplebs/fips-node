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
engine/fetch.sh         # first: the engine into engine/src (upstream + our patches)
./build_ios.sh          # device + simulator slices, plus build/ios/FipsNode.xcframework
./build_ios.sh device   # aarch64-apple-ios only
cargo test              # the tests run real nodes over loopback UDP on the Mac
```

The device slice is about 150 MB as an archive. A test C program that
links it for iOS 17 arm64 comes out at 27 MB, and it needs no extra
frameworks or `-l` flags.

The Rust toolchain is pinned in `rust-toolchain.toml` (1.94.1).

## The engine: upstream master plus two patches

The engine is **upstream jmcorgan/fips master at
`62a10e769c3d324e35303c96748e0209f7d1bafe`** (2026-12-08, 0.6.0-dev), which
`engine/UPSTREAM` records. The app launches on 0.6.0 and follows upstream
master daily: `engine/fetch.sh --bump`, then `cargo test` and `./build_ios.sh`.
Commit the new `engine/UPSTREAM`, and this sha, only when all of them pass.
`tests/lock.rs` fails if engine/src is not exactly UPSTREAM plus the patches,
or if this README names a different commit.

We carry two patches (`engine/patches/`). Both are the smallest cut of a
Nostr Vault patch:

| Patch | What | From NV | Why the node app needs it |
|---|---|---|---|
| 0001 | `ipv6tun/tun.rs`: iOS takes the app-owned TUN stubs, as Android does | D, TUN half only | Upstream master does not build for `aarch64-apple-ios` without it (4 errors, checked on a1ad22cd4) |
| 0002 | `Node::enable_embedded_control()`: an in-process control handle | B, the handle only | An extension cannot bind the control socket; `show_*` and `connect` go through this |

These Nostr Vault patches (`btcforplebs/fips` nv/master `22897aa7`) are
**not** carried:

- **D, native datagram API half**: this is for NV's browser relay. A packet
  tunnel node does not use it.
- **B, `add_peer` / `cache_identity` / runtime peer list**: NV adds note
  authors' Vaults at run time. The node app changes peers through the YAML.
- **A, `leaf_only` transit block, and its static-leaf suite**: upstream's
  `leaf_only` shapes only the bloom filter (our issue #216 is unanswered).
  The node app runs whatever upstream's leaf-only does.
- **C, `auto_reconnect: false` honours `max_retries`**: upstream fixed this
  (#212, d59122aa).
- **F, `reserved_npubs`**: NV's own-device session slots. The node app has
  no own-devices list.
- **H, lookup asks the tree parent after a refused filter (2 commits)**:
  this is a routing fix, not something an embedder needs. It belongs
  upstream on its own.
- **J, `local_candidate_ips`**: upstream offers `share_local_candidates`.
  #215 is still open. Bring J back if punch offers from a phone with the
  tunnel up turn out to advertise the wrong addresses.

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
§4-5 in the Buzz workspace. The engine moved from NV's pin to upstream master in S1b (2026-12-08).

## Not done here

- `.fips` DNS inside the tunnel (S5). The engine's responder binds `::1`. Set
  `dns.enabled: false` until S5 decides how the tunnel answers it.
- Nothing has run on a device yet. Memory use inside a packet tunnel is S0's
  question (Ted).
