#!/usr/bin/env bash
set -euo pipefail
ndk="${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME}"
case "$(uname -s)" in
    Linux) host=linux-x86_64 ;;
    Darwin) host=darwin-x86_64 ;;
    *) echo "Use Linux or macOS" >&2; exit 2 ;;
esac
bin="$ndk/toolchains/llvm/prebuilt/$host/bin"
mkdir -p "${1:?pass output jniLibs directory}"
out="$(cd "$1" && pwd -P)"
cd "$(dirname "$0")"
tmp="$(mktemp -d)"
trap 'rm -f "$tmp/kernel.o"; rmdir "$tmp"' EXIT
while read -r abi target cc; do
    mkdir -p "$out/$abi"
    "${RUSTC:-rustc}" --edition=2021 -O -C panic=abort -C relocation-model=pic --target "$target" --crate-type lib --emit=obj kernel.rs -o "$tmp/kernel.o"
    "$bin/$cc" -O2 -Wall -Wextra -Werror -shared -Wl,--no-undefined -Wl,-z,max-page-size=16384 -fvisibility=hidden -fPIC bridge.c "$tmp/kernel.o" -o "$out/$abi/libweave_qr_luma.so"
done <<'ABIS'
arm64-v8a aarch64-linux-android aarch64-linux-android26-clang
armeabi-v7a armv7-linux-androideabi armv7a-linux-androideabi26-clang
x86 i686-linux-android i686-linux-android26-clang
x86_64 x86_64-linux-android x86_64-linux-android26-clang
ABIS
