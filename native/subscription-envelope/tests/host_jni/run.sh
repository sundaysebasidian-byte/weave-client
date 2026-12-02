#!/usr/bin/env bash
# Linux JDK and Rust required. Exercises the production JNI bridge, not Android.
set -euo pipefail
root="$(cd "$(dirname "$0")/../../../.." && pwd)"
here="$root/native/subscription-envelope/tests/host_jni"
jdk="${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}"
if [[ ! -x "$jdk/bin/javac" || ! -f "$jdk/include/jni.h" ]]; then
    echo "Set JAVA_HOME to a Linux JDK, not a JRE." >&2; exit 2
fi
tmp="$(mktemp -d)"
trap 'rm -rf -- "$tmp"' EXIT
cargo build --release --locked --target-dir "$tmp/target" \
    --manifest-path "$root/native/subscription-envelope/Cargo.toml"
mkdir -p "$tmp/lib" "$tmp/empty"
cc -shared -fPIC -Wall -Wextra -Werror -Wl,--no-undefined \
    -I"$jdk/include" -I"$jdk/include/linux" "$root/app/src/main/cpp/weave_subscription_jni.c" \
    "$tmp/target/release/libweave_subscription_envelope.a" -ldl -lm -lpthread -o "$tmp/lib/libbridge.so"
"$jdk/bin/javac" -encoding UTF-8 -d "$tmp/classes" "$here/Probe.java" \
    "$root/app/src/main/java/io/weave/client/subscription/NativeSubscriptionEnvelope.java"
for dir in lib empty; do
    mode=disabled; [[ "$dir" != lib ]] || mode=enabled
    "$jdk/bin/java" -Xcheck:jni -Djava.library.path="$tmp/$dir" -cp "$tmp/classes" \
        io.weave.client.subscription.Probe "$mode"
done
echo "Linux JVM JNI and fallback passed"
