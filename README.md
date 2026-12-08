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
  - `FipsVpnService`: a VPN for `fd00::/8` only. The app is left out of
    its own VPN, and IPv4 is left alone.
  - `key/`: the node key, wrapped by an Android Keystore AES-GCM key and
    kept in no-backup storage. A failed read is an error and never a new
    key. The key can be shown, imported or replaced, each behind a confirm.
    The A1 plain-text key moves over once and keeps its npub.
  - `config/`: the starter YAML and the rules. The rules refuse damus and
    nos.lol and any nsec in the YAML. Rust enforces the same rules again at
    start (`rust/src/rules.rs`).
  - `ui/`: one screen per file.
  - Most of `key/`, `config/` and the node key screen come from Tidy's
    duplicate (`fips-node-android-tidy` c2f8da8), with Tidy's tests.
- Colors are fips.network with gray panels. They are the same tokens as
  Tory's `FipsNodeTheme.swift`.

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

## Peers with zero setup

The starter config is leaf-only, binds UDP on a random port (never a fixed
open port), and uses Nostr rendezvous on relay.primal.net +
relay.btcforplebs.com with `policy: open`. The node finds the FIPS nodes
that advertise there and connects to them by itself. There are no seed
addresses in the app.

Emulator proof (2026-12-08):
- An upgrade over the A1 build kept npub10hfk8…lvqx29, and the plain-text
  key file was moved into Keystore and removed.
- Discovery saw 39 adverts and connected **2 public peers** within 3 s.
- `ping6` from the emulator to a Mac node (`cargo run --example host_peer`,
  the same discovery settings, nothing configured on either side): **6/6
  replies**, about 330 ms, routed through those public peers.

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
- **`policy: open` accepts any node** that advertises on our two relays.
  Leaf-only limits what it carries for them, but upstream's `leaf_only`
  shapes only the bloom filter (issue #216).
- **`.fips` names do not resolve.** The engine's DNS listens on `[::1]:5354`
  inside the app, and the VPN sets no DNS server. k0sti's TUN-level DNS
  intercept is the model for doing this later.
- **TCP MSS is not clamped.** The VPN MTU is 1280, so local TCP fits, but
  fipsnode clamps only held SYNs.
- No always-on VPN or boot start, no battery work, and no
  real-phone run yet (emulator only). There is no release signing; it is
  debug builds only.

## Credits

Started from [k0sti/fips-android](https://github.com/k0sti/fips-android)
(MIT, © 2026 Kosti; `LICENSE.k0sti-fips-android`): the Gradle and Compose
scaffolding, the VpnService shape (VPN first, the app excluded from its own
VPN, fd handed to Rust), and the icon. Its UniFFI layer and its April FIPS
fork are replaced by fipsnode.
