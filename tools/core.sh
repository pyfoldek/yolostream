#!/bin/sh
# Builds the core in Rust for Android into engine/src/main/jniLibs. Needs cargo-ndk and the NDK.
set -eu
cd "$(dirname "$0")/.."
out="$PWD/engine/src/main/jniLibs"
set --
for abi in ${YOLO_ABIS:-arm64-v8a}; do set -- "$@" -t "$abi"; done
RUSTFLAGS="${RUSTFLAGS:-} -C link-arg=-Wl,-z,max-page-size=16384" cargo ndk "$@" -P 26 -o "$out" build --release --locked -p stremio-core-kotlin
find "$out" -name '*.so' ! -name 'libstremio_core_kotlin.so' -delete
ls -l "$out"/*
