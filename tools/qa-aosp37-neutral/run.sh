#!/usr/bin/env bash
set -euo pipefail
umask 077
q=tools/qa-aosp37-neutral
runner=$RUNNER_TEMP
[[ -d "$runner" && ! -L "$runner" && "$runner" == /* ]]
export ANDROID_USER_HOME="$runner/weave-aosp37-neutral-user"
export ANDROID_EMULATOR_HOME="$runner/weave-aosp37-neutral-emulator"
export ANDROID_AVD_HOME="$runner/weave-aosp37-neutral-avds"
export ANDROID_ADB_SERVER_PORT=5041 ADB_MDNS_AUTO_CONNECT=''
export WEAVE_ISOLATED_EMULATOR=1 WEAVE_TEST_ADB_PORT=5041 WEAVE_TEST_BOOT_TIMEOUT=840
export WEAVE_TEST_STOCK_LAUNCHER=com.android.launcher3
export WEAVE_TEST_RESULTS="$runner/weave-aosp37-neutral-results"
results=$WEAVE_TEST_RESULTS
[[ -d "$results" && ! -L "$results" && -e "$results/image-receipt.json" && ! -e "$results/neutral-terminal.json" ]]
for d in "$ANDROID_USER_HOME" "$ANDROID_EMULATOR_HOME" "$ANDROID_AVD_HOME";do
 [[ ! -e "$d" && ! -L "$d" ]];mkdir -m 700 "$d"
done
adb="$ANDROID_HOME/platform-tools/adb"
emulator="$ANDROID_HOME/emulator/emulator"
avdmanager=$(command -v avdmanager)
[[ -x "$adb" && -x "$emulator" && -x "$avdmanager" ]]
python3 "$q/owner.py" preflight "$emulator" "$results" | tee "$results/neutral-preflight.txt"
printf 'no\n' | "$avdmanager" create avd -n weave-aosp37-neutral -k 'system-images;android-37.0;default;x86_64' 2>&1 | tee "$results/avd-create.txt"
python3 "$q/owner.py" run "$adb" "$emulator" "$results" -- python3 "$q/guest.py"
