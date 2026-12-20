#!/usr/bin/env bash
set -euo pipefail

export ANDROID_HOME="${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
avd="${WEAVE_AVD_NAME:-weave-ui}"
emulator="$ANDROID_HOME/emulator/emulator"

[[ -x "$emulator" ]] || { printf 'Android emulator not found at %s\n' "$emulator" >&2; exit 1; }
"$emulator" -list-avds | grep -Fxq "$avd" || {
  printf 'Missing AVD %s. Create the single approved UI AVD first.\n' "$avd" >&2
  exit 1
}

# One foreground, software-rendered instance avoids duplicate 2 GB guests and makes its lifetime
# visible to the caller. Stop this process with Ctrl-C when the test session ends.
exec "$emulator" -avd "$avd" -no-window -no-audio -no-boot-anim -gpu off -no-snapshot
