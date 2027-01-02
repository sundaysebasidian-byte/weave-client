#!/usr/bin/env bash
set -euo pipefail
dst="/data/local/tmp/$(basename "$1")"
adb push "$1" "$dst"
shift
adb shell chmod 700 "$dst"
adb shell "$dst" "$@"
