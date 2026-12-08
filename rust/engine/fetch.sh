#!/bin/bash
# Puts the FIPS engine fipsnode builds against in engine/src: upstream
# jmcorgan/fips at the commit in engine/UPSTREAM, plus engine/patches/*.patch
# (the only changes we carry). Cargo.toml points at engine/src by path.
#
#   engine/fetch.sh           # check out engine/UPSTREAM, apply the patches
#   engine/fetch.sh --bump    # move engine/UPSTREAM to upstream master HEAD first
#
# Daily tracking: run --bump, then `cargo test` and ./build_ios.sh; commit
# engine/UPSTREAM (and any refreshed patch) only if all of it passes. A patch
# that no longer applies stops the script: refresh it by hand, or drop it if
# upstream took the change.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
URL="https://github.com/jmcorgan/fips.git"
SRC="$HERE/src"

if [ ! -d "$SRC/.git" ]; then
    git clone --quiet --no-checkout "$URL" "$SRC"
fi
git -C "$SRC" fetch --quiet origin master

if [ "${1:-}" = "--bump" ]; then
    git -C "$SRC" rev-parse origin/master > "$HERE/UPSTREAM"
    echo "engine/UPSTREAM -> $(cat "$HERE/UPSTREAM")"
fi
SHA="$(tr -d '[:space:]' < "$HERE/UPSTREAM")"
git -C "$SRC" cat-file -e "${SHA}^{commit}" 2>/dev/null || git -C "$SRC" fetch --quiet origin "$SHA"

git -C "$SRC" am --abort >/dev/null 2>&1 || true
git -C "$SRC" checkout --quiet --force --detach "$SHA"
git -C "$SRC" clean -fdq
for p in "$HERE"/patches/*.patch; do
    git -C "$SRC" -c user.name=fipsnode -c user.email=fipsnode@localhost am --quiet --committer-date-is-author-date "$p" \
        || { echo "error: $(basename "$p") does not apply to $SHA" >&2; git -C "$SRC" am --abort; exit 1; }
done
echo "engine/src = upstream $SHA + $(ls "$HERE"/patches/*.patch | wc -l | tr -d ' ') patches ($(git -C "$SRC" rev-parse --short HEAD))"
