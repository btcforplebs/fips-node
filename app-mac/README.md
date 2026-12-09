# FIPS Node (beta) for Mac

The home Mac as a full FIPS node, so the iPhone's FIPS Node can link to it.
App `com.havenapp.fipsnode.mac` + packet tunnel app extension
`com.havenapp.fipsnode.mac.tunnel` (NEPacketTunnelProvider), team 525WQ48Y72.
Dev signing only: no App Store Connect record, no TestFlight.

- **Node**: Tao's `FipsNodeStatusRoot` over `App/TunnelSource.swift` (a copy of
  the iOS one in `app/`, checking the Mac rules).
- **Link iPhone**: a QR the phone scans in Advanced -> Add peer:
  `fips:<npub>?udp=<lan-ip>:<port>&udp=…&name=<Mac name>` (`App/PairLink.swift`).
  The phone keeps the peer on the device. The QR follows DHCP changes (rechecked every 5 s).
- **Settings**: Tory's `FipsNodeSettingsView`, checked by `MacEngineValidator`
  (schema, `MacConfigRules`, then `FipsNodeValidateConfig`).
- **Key** (Advanced): Tidy's `NodeKeyView`. The mesh key is made silently on
  first launch, in Keychain group `525WQ48Y72.com.havenapp.fipsnode.mac.shared`;
  it is never an account key.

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
open -a /Applications/FipsNodeMac.app --args -snapshot /tmp/snap -tabs node,pair   # PNGs, no Screen Recording needed
open -a /Applications/FipsNodeMac.app --args -snapshot /tmp/snap -tabs menubar     # menu bar icon + panel PNGs (node on)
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

## Menu bar

While the node is on, the FIPS logo as a one-colour template (the logo's
outline, filled; the Android status icon is the same outline) sits in the menu bar. Its panel has the on/off switch,
the direct peer count (`show_peers`), Show QR for iPhone, Open window and
Quit. Closing the window while the node is on keeps the app in the menu bar
(no Dock icon); with the node off, closing the window quits. Quit turns the
node off first, so FIPS never runs with no icon to show it.
Tests: `xcodebuild test -scheme FipsNodeMac -only-testing:FipsNodeMacTests`.
