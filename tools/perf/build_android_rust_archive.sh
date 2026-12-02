#!/usr/bin/env bash
# Compile one dependency-locked staticlib crate with the same NDK as Weave.
# Usage: build_android_rust_archive.sh Cargo.toml arm64-v8a /path/to/ndk
set -euo pipefail
[[ $# == 3 ]] || { echo 'usage: MANIFEST ANDROID_ABI NDK_PATH' >&2; exit 2; }
manifest="$1"; abi="$2"; ndk="$3"
case "$abi" in
  arm64-v8a)   target=aarch64-linux-android; cc_target=$target;;
  armeabi-v7a) target=armv7-linux-androideabi; cc_target=armv7a-linux-androideabi;;
  x86)         target=i686-linux-android; cc_target=$target;;
  x86_64)      target=x86_64-linux-android; cc_target=$target;;
  *) echo "unsupported Android ABI: $abi" >&2; exit 2;;
esac
grep -Eq '^Pkg.Revision[[:space:]]*=[[:space:]]*29\.0\.14206865[[:space:]]*$' "$ndk/source.properties" || {
  echo 'Weave requires NDK 29.0.14206865' >&2; exit 2; }
case "$(uname -s)" in
  Linux) os=linux-x86_64;; Darwin) os=darwin-x86_64;;
  *) echo 'run under Linux or macOS' >&2; exit 2;;
esac
bin="$ndk/toolchains/llvm/prebuilt/$os/bin"
cc="$bin/${cc_target}26-clang"
[[ -x "$cc" ]] || { echo "missing NDK compiler: $cc" >&2; exit 2; }
key=${target//-/_}
upper=$(printf %s "$key" | tr '[:lower:]' '[:upper:]')
env "CARGO_TARGET_${upper}_LINKER=$cc" "CC_${key}=$cc" "AR_${key}=$bin/llvm-ar" \
  cargo build --manifest-path "$manifest" --target "$target" --lib --locked --release --message-format=json
