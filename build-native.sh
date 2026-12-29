#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
: "${NDK_TOOLCHAIN:?Point to the Android NDK prebuilt toolchain directory}"
for abi in arm64-v8a x86_64; do
    case "$abi" in
        arm64-v8a) target=aarch64-linux-android;;
        x86_64) target=x86_64-linux-android;;
    esac
    mkdir -p "native/$abi"
    "$NDK_TOOLCHAIN/bin/${target}28-clang" -O2 -fPIE -pie -ldl \
        native-source/java-launcher.c -o "native/$abi/libbhjava.so"
    "$NDK_TOOLCHAIN/bin/llvm-strip" "native/$abi/libbhjava.so"
    cp "$NDK_TOOLCHAIN/sysroot/usr/lib/$target/libc++_shared.so" "native/$abi/"
    "$NDK_TOOLCHAIN/bin/llvm-strip" --strip-debug "native/$abi/libc++_shared.so"
    rm -f "native/$abi/libbhjava21.so" "native/$abi/libbhjava25.so"
done
