#!/usr/bin/env bash
# Host callback regression on the actual Android monitor, not a model of its decisions.
# For an old revision, set WEAVE_VPN_SOURCE to its production VPN sources, and use --baseline
# to omit the test of the new backup-arrival callback, which did not exist on the baseline.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
src="${WEAVE_VPN_SOURCE:-$here/../../../app/src/main/java/io/weave/client/core/vpn}"
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT
checks=( "$here"/{FakeOs,FakeNet,HandoverCheck}.kt )
if [[ "${1:-}" != --baseline ]]; then checks+=("$here/BackupArrivalCheck.kt"); fi
"${KOTLINC:-kotlinc}" "$src"/{NetworkAvailabilityTracker,NetworkPathChanges,UnderlyingNetworkMonitor}.kt \
    "${checks[@]}" -include-runtime -d "$out/check.jar"
java -cp "$out/check.jar" io.weave.client.core.vpn.HandoverCheckKt
if [[ "${1:-}" != --baseline ]]; then java -cp "$out/check.jar" io.weave.client.core.vpn.BackupArrivalCheckKt; fi
