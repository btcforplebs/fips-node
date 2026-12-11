# FIPS Node (beta) for Mac

The home Mac as a full FIPS node, so the iPhone's FIPS Node can link to it.
App `com.havenapp.fipsnode.mac` + packet tunnel app extension
`com.havenapp.fipsnode.mac.tunnel` (NEPacketTunnelProvider), team 525WQ48Y72.
Dev signing only: the Mac app has no App Store Connect record and no TestFlight
build. (The iOS app is on internal TestFlight, builds 2 and 3; see `app/README.md`.)

The window follows the iPhone's layout (fips-android's, Logen FIPS-MAIN
2b1ed353): Home, and one page at a time opened from it with a back arrow
(Escape or Command-[ also go back). `App/MacHome.swift`, `App/MacWaysPage.swift`;
the parts shared with the iPhone are in `../app/App` (Look, HomeParts,
PeersPage, PeerPaths, WaysCore, SetupCards), built for both.

- **Home**: the power ring over the mesh, "FIPS is on/off", the stats strip
  (Peers · Up · Best ping), the npub with copy, Link your iPhone, Peers, Ways
  to connect, the Advanced switch. The first click shows one card (the VPN
  prompt), skipped on a Mac that already has a saved config.
- **Link your iPhone**: a QR the phone scans with Link a Device:
  `fips:<npub>?udp=<lan-ip>:<port>&udp=…&name=<Mac name>` (`App/PairLink.swift`).
  The phone keeps the peer on the device. The QR follows DHCP changes (rechecked every 5 s).
- **Peers**: the iPhone's page: linked now with every path, public nodes,
  added by hand, Add a peer (no Scan or paste: the phone scans the Mac).
- **Ways to connect**: LAN on the fixed UDP port (where phones dial it) and
  the internet peers the config lists. No switches: no Bonjour, Bluetooth or
  Nostr on the Mac (rules below).
- **Advanced** (behind the switch): Node (Tao's `FipsNodeStatusRoot`, details
  only, over `App/TunnelSource.swift`, a copy of the iOS one checking the Mac
  rules), Settings (Tory's `FipsNodeSettingsView`, checked by
  `MacEngineValidator`: schema, `MacConfigRules`, then
  `FipsNodeValidateConfig`) and Key (Tidy's `NodeKeyView`). The mesh key is
  made silently on first launch, in Keychain group
  `525WQ48Y72.com.havenapp.fipsnode.mac.shared`; it is never an account key.

## Rules (Logen's B: the home IP never goes out)

`App/MacConfigRules.swift`, checked on save and before every start: Nostr
rendezvous **off** (even `configured_only` with `advertise: false` would send
the Mac's candidates to peers in DMs through relays), nothing advertised,
UDP only on one **fixed** port (the QR carries it), no key in the config, and
no damus or nos.lol. The relay lists stay primal and btcforplebs in case
someone turns Nostr back on later. It is a full node, not leaf-only, and it
accepts any peer that dials in. Off-LAN reach (a rented middleman) is not
built yet.

## Build

```sh
../rust/build_macos.sh             # engine/fetch.sh first if engine/src is missing
scripts/build.sh                   # signed app in build/dd/Build/Products/Release
FIPS_PKGS=/path/to/detached scripts/build.sh   # build against fixed sibling commits
ditto build/dd/Build/Products/Release/FipsNodeMac.app /Applications/FipsNodeMac.app
open -a /Applications/FipsNodeMac.app --args -autostart YES   # turn FIPS on at launch
open -a /Applications/FipsNodeMac.app --args -snapshot /tmp/snap -tabs home,peers,ways,pair   # PNGs, no Screen Recording needed
open -a /Applications/FipsNodeMac.app --args -snapshot /tmp/snap -tabs menubar     # menu bar dot + panel PNGs
```

Profiles: Mac dev profiles from the portal (bundle ids from the portal,
dev profiles, a registered Mac), fetched with the ASC
API into `build/profiles/{app,tunnel}.provisionprofile` (not committed). The
first start shows the macOS "add VPN configurations" prompt, which needs a
person at the Mac.

Traps: the Mac engine carries the CoreBluetooth BLE transport, so both targets
link CoreBluetooth. `rust/build_macos.sh` keeps build-time deps unstripped,
because a stripped proc-macro dylib fails dyld on macOS 27. The tunnel
extension is sandboxed (macOS requires it); the app is not, so `-snapshot`
can write anywhere.

## Bridge and .fips names

The tunnel opens the bridge on `127.0.0.1:4240` with the client contract only
(`status`, `resolve`; no `hello`/`dial`/`linked`), so Nostr Vault on this Mac
can find the node, and answers `<npub>.fips` like the iOS tunnel
(`docs/BRIDGE_CONTRACT.md`). A config saved by the first Mac starter
(`dns.enabled: false`) is turned on once (`App/MacDNSUpgrade.swift`).

## Menu bar

A small dot sits in the menu bar: light blue (#5ab7e0) while the node is on,
grey while it is off. Its panel has the on/off switch, the direct peer count
(`show_peers`), Show QR for iPhone, Open window and Quit. Closing the window
keeps the app in the menu bar (no Dock icon). Quit turns the node off first,
so FIPS never runs with no dot to show it.
Tests: `xcodebuild test -scheme FipsNodeMac -only-testing:FipsNodeMacTests`.
