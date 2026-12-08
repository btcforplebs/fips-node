#!/bin/bash
# Builds libfipsnode_jni.so for arm64-v8a (phones) and x86_64 (emulators on
# Intel) into android/app/src/main/jniLibs. Gradle does not run this: run it
# before ./gradlew assemble.
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
export PATH="$HOME/.cargo/bin:$PATH"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$(ls -d "$SDK"/ndk/* | sort -V | tail -1)}"
IOS_RUST="$HERE/../fips-node-ios/rust"
[ -d "$IOS_RUST/engine/src/.git" ] || "$IOS_RUST/engine/fetch.sh"
cd "$HERE/rust"
for t in aarch64-linux-android x86_64-linux-android; do rustup target add "$t" >/dev/null; done
cargo ndk -t arm64-v8a -t x86_64 --platform 26 -o "$HERE/android/app/src/main/jniLibs" build --release
ls -l "$HERE"/android/app/src/main/jniLibs/*/libfipsnode_jni.so
