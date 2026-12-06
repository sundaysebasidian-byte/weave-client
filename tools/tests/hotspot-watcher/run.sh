#!/usr/bin/env bash
# Android callback façade only. Compiles and exercises production watcher/timer and binding code.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
src="${WEAVE_VPN_SOURCE:-$here/../../../app/src/main/java/io/weave/client/core/vpn}"
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT
"${KOTLINC:-kotlinc}" "$src"/{ShareBindings,HotspotShareWatcher}.kt "$here"/*.kt -include-runtime -d "$out/check.jar"
java -cp "$out/check.jar" io.weave.client.core.vpn.CheckKt
