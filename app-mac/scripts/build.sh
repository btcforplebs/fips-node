#!/bin/bash
# Mac build, dev-signed (no App Store Connect record, no TestFlight).
#   scripts/build.sh     # lib (macOS arm64) if missing + app + tunnel, signed
# Profiles: build/profiles/{app,tunnel}.provisionprofile, portal Mac dev
# profiles for com.havenapp.fipsnode.mac(.tunnel) on 525WQ48Y72 that list
# this Mac (see README). One build at a time: the Mac is shared.
set -euo pipefail
cd "$(dirname "$0")/.."
GROUP=525WQ48Y72.com.havenapp.fipsnode.mac.shared
CERT=${CERT:-7CEEFAD1BDD0312B3E05407D2241D5D1529974E4}  # Apple Development: LOGAN D DETTY
[ -d ../rust/build/macos/FipsNode.xcframework ] || ../rust/build_macos.sh
# The sibling packages: live checkouts by default; FIPS_PKGS=<dir> builds
# against detached worktrees there (when a sibling's tree is mid-edit).
export FIPS_PKGS="${FIPS_PKGS:-../..}"
xcodegen generate -q
xcodebuild -project FipsNodeMac.xcodeproj -scheme FipsNodeMac -configuration Release \
  -destination 'generic/platform=macOS' -derivedDataPath build/dd ARCHS=arm64 ONLY_ACTIVE_ARCH=YES CODE_SIGNING_ALLOWED=NO build -quiet \
  > build/xcodebuild.log 2>&1 || { tail -30 build/xcodebuild.log; exit 1; }
P=build/dd/Build/Products/Release
sign() { # bundle profile extra-entitlements-json
  local b=$1 prof=$2 ent; ent=$(mktemp)
  cp "$prof" "$b/Contents/embedded.provisionprofile"
  security cms -D -i "$prof" | plutil -extract Entitlements xml1 -o "$ent" -
  plutil -replace com\\.apple\\.developer\\.networking\\.networkextension -json '["packet-tunnel-provider"]' "$ent"
  plutil -replace keychain-access-groups -json "[\"$GROUP\"]" "$ent"
  for k in $3; do plutil -replace "${k//./\\.}" -bool YES "$ent"; done
  codesign --force --timestamp=none --generate-entitlement-der --entitlements "$ent" --sign "$CERT" "$b"
}
sign "$P/FipsNodeMac.app/Contents/PlugIns/FipsNodeMacTunnel.appex" build/profiles/tunnel.provisionprofile \
  "com.apple.security.app-sandbox com.apple.security.network.client com.apple.security.network.server"
# The app itself is not sandboxed (a dev build; it writes -snapshot PNGs
# where it is told). The tunnel extension is, as macOS requires.
sign "$P/FipsNodeMac.app" build/profiles/app.provisionprofile ""
codesign --verify --deep --strict "$P/FipsNodeMac.app" && echo "SIGNED-OK $P/FipsNodeMac.app"
