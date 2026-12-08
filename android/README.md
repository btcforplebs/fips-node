# FIPS Node (beta) for Android, working name

The Android twin of the iOS FIPS Node app. There is one big switch, and when
it is on you have FIPS: this phone runs a FIPS mesh node behind a VPN that
routes only `fd00::/8`. There is no setup. The mesh key is made silently on
first run. It is the node's own key and is never a Nostr account key.
Settings, YAML and key import live under **Advanced**.

This is a local repository only, with no remote, because pushing would
publish it.

## Layout

- `rust/`: `fipsnode-android`, JNI over **fipsnode** (`../fips-node-ios/rust`,
  upstream jmcorgan/fips master `a1ad22cd4` + 2 patches). The VpnService
  hands its TUN fd to Rust, and Rust reads and writes it, so no packet
  crosses JNI.
- `android/`: the app (Kotlin, Compose).
  - `node/`: `MeshTunnelService`, a VPN for `fd00::/8` only (`TunnelPlan`:
    the app is left out of its own VPN, IPv4 bypasses it, MTU 1280). Starts
    and stops run in order on one thread. `Node` is the switch state.
  - `key/`: the node key, wrapped by an Android Keystore AES-GCM key and
    kept in no-backup storage. A failed read is an error and never a new
    key. The key can be shown, imported or replaced, each behind a confirm.
    The A1 plain-text key moves over once and keeps its npub.
  - `config/`: the starter YAML and the rules. The rules refuse damus and
    nos.lol and any nsec in the YAML. Rust enforces the same rules again at
    start (`rust/src/rules.rs`).
  - `ui/`: Home (one big switch, a glowing 3D mesh behind it when on, real
    stats only, no title text), Advanced, Node key. `Look.kt` holds the
    colors, `MeshBackdrop.kt` the mesh (a port of the iOS one: 30 fps cap,
    stops when off, in the background or with animations off).
  - `nearby/` (Tara's module): "Find phones nearby", off by default.
    `MeshTunnelService` starts `NearbyRunner` once the node is up and stops
    it before the node stops; `NearbySwitch` sits on Home. It dials only
    through `FipsNative.connectLocal` (Rust allows private/link-local IPv4).
  - The icon is the FIPS logo (https://fips.network/fips_logo.png) on its
    own navy, as an adaptive icon; the status bar uses a one-color mesh mark.
  - Most of `key/`, `config/` and the node key screen come from Tidy's
    duplicate (`fips-node-android-tidy` c2f8da8), with Tidy's tests.
- Colors are the iOS app's (Tory's `FipsNodeTheme.swift`): page #0d1117,
  panels #151525, cyan #5ab7e0, bright cyan #a8e0f5, green only for On.
- The Gradle build, VpnService, screens and icon were written fresh in
  December 2026 (`tal/android-shell`); nothing from earlier scaffolding is
  left.

## Build

```sh
./build_rust.sh                         # .so for arm64-v8a + x86_64 into android/app/src/main/jniLibs
cd android
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew assembleDebug testDebugUnitTest
(cd ../rust && cargo test)              # the Rust tests run on the Mac
```

`build_rust.sh` runs `../fips-node-ios/rust/engine/fetch.sh` if the engine
is not checked out yet. Relays are relay.primal.net + relay.btcforplebs.com
(fipsnode's default when the YAML names none).

## Peers are added by hand (configured_only)

The phone never posts its address on public relays (Logen: his home IP is
never published). The starter config is leaf-only, binds UDP on a random
port, and runs Nostr rendezvous as `policy: configured_only` with
`advertise: false` and `advertise_on_nostr: false`. So a new node has
**0 peers**, and Home says "0 peers: add a peer in Advanced". The rules
(Rust `rules.rs`, at save and again at start) refuse `policy: open`,
`advertise: true` (also when left out, since the engine default is true),
and a UDP transport with `advertise_on_nostr`, `public` or `external_addr`.
They also refuse every transport except UDP, a fixed UDP port, and a .fips
DNS bound off loopback.

A peer goes under `peers:` with an address, or with `via_nostr: true` to
reach it through the relays by encrypted messages to that peer only.
Zero-setup peers through a rented middle node may come later; they are not
built yet.

Emulator proof (2026-12-08, A3): the starter came up with 0 peers and Home
showed "0 peers: add a peer in Advanced". After adding a Mac node
(`cargo run --example host_peer -- 2121`) as a peer at `10.0.2.2:2121`,
peers went to 1 and `ping6` to its mesh address returned 4/4 at about 4 ms.

## Help route for others (A4)

Advanced has a switch, **Help route for others**, off by default: "Uses more
battery and data, and other people's traffic passes through this phone."
It is the only way the node runs with `leaf_only: false`. The saved YAML
must still say `leaf_only: true`, and `rules::for_start` turns it off at
start only when the switch is on, then checks every other rule again
(configured_only and no advertising stay). Home shows the engine's own
`is_leaf_only` from `show_status` as "Own traffic only" / "Helps route for
others". Emulator check 2026-12-08: the switch is off at first, and after
it is turned on and FIPS restarted, Home reads "Helps route for others".

Until 2026-12-08 the starter used `policy: open` (2 public peers in 3 s);
A3 removed it because it posts the phone's public IP:port on the relays.

## Tests

- Rust (`rust/src/fd_tun.rs`, run on the Mac with a datagram socketpair as
  the TUN):
  - A packet written to the TUN is answered on the TUN.
  - Two nodes carry a packet TUN to TUN.
  - Stop closes the fd, and so does a failed start.
  - The app's Kotlin `DEFAULT_YAML` is valid and starts a node, while an
    empty config does not.
- Kotlin unit tests:
  - The key store makes a key once and then reuses it. The file is private.
    A damaged key is refused and never replaced. An invalid key is never
    saved.
  - Status and peer-count parsing.
  - The config store saves only YAML that validates.
- Emulator (arm64, Android 15), checked by hand 2026-12-08:
  - The switch brings the node up, and the status shows the npub, the
    `fd…` address, uptime, packets and peers.
  - Both relays connect.
  - IPv4 keeps working while the VPN is on.
  - The same npub comes back after a reinstall.
  - The switch turns the node off and removes `tun0`.

## What's missing

- **No friendly settings forms yet** (the iOS forms are Tory's). There is
  only the raw YAML editor with Check/Save/Reset, which applies at the next
  start.
- **No peers out of the box.** `policy: open` is refused (see above);
  upstream's `leaf_only` shapes only the bloom filter (issue #216), so an
  open node would also carry strangers' traffic.
- **`.fips` names do not resolve.** The engine's DNS listens on `[::1]:5354`
  inside the app, and the VPN sets no DNS server. A TUN-level DNS
  intercept would need building here.
- **TCP MSS is not clamped.** The VPN MTU is 1280, so local TCP fits, but
  fipsnode clamps only held SYNs.
- No always-on VPN or boot start, no battery work, and no
  real-phone run yet (emulator only). There is no release signing; it is
  debug builds only.

## Nearby (module `android/nearby`)

"Find phones nearby" on Home, off by default, with the line "Nearby devices
can see this device is here." Ported from Nostr Vault's Android lanes L1-L4
(Wi-Fi Direct, and DNS-SD `_fips._udp` on one Wi-Fi or a hotspot). No
Bluetooth: the config rules run UDP only.

- Local link only. The advert carries the mesh npub, `v` and the UDP port,
  never an IP, never an account key, and nothing goes on a relay. Dials only
  private or link-local IPv4 (`NearbyAddress`); addresses are never logged.
- The hook is two lines in the service that runs the node:
  `NearbyRunner(this, FipsControlEngine(FipsNative::statusJson, FipsNative::control, FipsNative::connectLocal))`,
  `start()` once the node is up, `stop()` when it stops. Reads use
  `show_transports` and `show_peers`; dials go through Tom's
  `FipsNative.connectLocal`, which checks the address again in Rust. UI:
  `NearbySwitch(nodeOn, colors)`.
- Records with a `scope` TXT key (upstream LAN rendezvous overlays) are
  skipped. `node.rendezvous.lan` stays off (rules.rs refuses it): this module
  is the LAN advert. It works with leaf-only on or off ("Help route").
