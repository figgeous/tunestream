#!/usr/bin/env bash
# Builds the Rust core for Android and stages the .so files and the tune index where Gradle expects them.
set -euo pipefail
cd "$(dirname "$0")/.."
cargo ndk -t arm64-v8a -t x86_64 build --release -p tunestream-core
for abi in arm64-v8a:aarch64-linux-android x86_64:x86_64-linux-android; do
  mkdir -p "android/app/staged/jniLibs/${abi%%:*}"
  cp "target/${abi##*:}/release/libtunestream_core.so" "android/app/staged/jniLibs/${abi%%:*}/"
done
mkdir -p android/app/staged/assets
cp ~/.folkfriend/folkfriend-non-user-data.json android/app/staged/assets/
