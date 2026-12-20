#!/usr/bin/env bash
set -euo pipefail

root_dir="$(cd "$(dirname "$0")/.." && pwd)"
cd "$root_dir"
export ANDROID_HOME="${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"

serial="${WEAVE_ANDROID_SERIAL:-emulator-5554}"
if "$ANDROID_HOME/platform-tools/adb" -s "$serial" get-state >/dev/null 2>&1; then
  ./gradlew --offline --build-cache --parallel \
    testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:connectedDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.class=io.weave.client.ui.SettingsScreenUiTest,io.weave.client.ui.ProductExperienceUiTest
else
  ./gradlew --offline --build-cache --parallel \
    testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest
  printf 'UI emulator %s is not online. Build and unit tests passed, UI tests were skipped.\n' "$serial" >&2
  exit 2
fi
