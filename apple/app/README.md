# FIPS Node (beta): iOS app (S2)

Container app `com.havenapp.fipsnode` + packet tunnel `com.havenapp.fipsnode.tunnel`,
team 525WQ48Y72, dev signing only (no App Store Connect record, no TestFlight).
Template: Ted's S0 spike (`REPOS/fips-node-ios-ted-s0`).

- **Node tab**: Tao's `FipsNodeStatusRoot` (switch, real stats, 3D mesh). `App/TunnelSource.swift`
  implements `StatusSource` with one `sendProviderMessage` per call (`Shared/Shared.swift`).
- **Settings tab**: Tory's `FipsNodeSettingsView`, checked by `EngineValidator`
  (schema check, then `FipsNodeValidateConfig`).
- **Key tab** (only with Advanced on): Tidy's `NodeKeyView`. The first key is made silently at launch
  (`NodeKeyStore.loadOrGenerate`) in Keychain group `525WQ48Y72.com.havenapp.fipsnode.shared`,
  which the tunnel reads (`load()`, never generates). No App Group: the ASC API can't make one,
  and the YAML rides in the VPN profile's `providerConfiguration`.
- **First launch**: one switch → system VPN prompt → FIPS on. On-demand keeps it up on any network.
- **Defaults** (`App/NodeConfig.swift`): leaf-only, a random UDP port picked once (20000–60999),
  Nostr rendezvous on relay.primal.net + relay.btcforplebs.com only.

## Build

```sh
../rust/engine/fetch.sh && ../rust/build_ios.sh   # engine = upstream a1ad22cd4 + patches
scripts/build.sh --sim                            # simulator
scripts/build.sh                                  # device, signed with build/profiles/*.mobileprovision
xcrun devicectl device install app --device <udid> build/dd/Build/Products/Release-iphoneos/FipsNode.app
```

Profiles are dev profiles from the portal (bundle ids F6D23J7YQG / XNP77ASSY9, profiles
5J7NS8Z4CM / VBD4NU8726), fetched with the ASC API into `build/profiles/` (not committed).
The last node status is mirrored to `Documents/last_status.json` for `devicectl device copy from`.
Sibling packages are path dependencies: `../../fips-node-status-tao`, `../../fips-node-settings-tory`,
`../../fips-node-keys-tidy`.
