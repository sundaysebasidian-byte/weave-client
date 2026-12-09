#!/usr/bin/env bash
set -euo pipefail
serial=${1:?}
[[ ${WEAVE_ISOLATED_EMULATOR:-} == 1 && "$serial" == emulator-5580 ]]
[[ $(git diff ec7ef2e8cca9f479d2c8ee6554c3fad5b19c53bc HEAD -- . ":(exclude).github/workflows/qa-android-visual-api35.yml" ":(exclude)tools/qa-android-visual-early.sh" ":(exclude)app/src/androidTest/java/io/weave/client/ui/WeaveThemeVisualTest.kt") == "" ]]
results=${WEAVE_TEST_RESULTS:?}
adb="${ANDROID_HOME:?}/platform-tools/adb"
target=("$adb" -P "${WEAVE_TEST_ADB_PORT:?}" -s "$serial")
log_pid=''
cleanup() {
    [[ -z "$log_pid" ]] || kill "$log_pid" 2>/dev/null || true
}
trap cleanup EXIT
"${target[@]}" logcat -v threadtime -T 1 > "$results/logcat.txt" 2>&1 &
log_pid=$!
python3 tools/wait-android-ready.py "$serial" | tee "$results/readiness.txt"
[[ $("${target[@]}" shell getprop ro.build.version.sdk | tr -d '\r') == 35 ]]
[[ $("${target[@]}" shell getprop ro.product.cpu.abi | tr -d '\r') == x86_64 ]]
"${target[@]}" shell svc power stayon true
"${target[@]}" shell input keyevent KEYCODE_WAKEUP
"${target[@]}" shell wm dismiss-keyguard
apk=app/build/outputs/apk/debug/app-x86_64-debug.apk
testapk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
{
    printf "source_base=ec7ef2e8cca9f479d2c8ee6554c3fad5b19c53bc\nsource_tree=75aed09391659eee68841174b5a1e89848ec520c\n"
    printf "qa_commit=%s\nrun=%s/%s\n" "$(git rev-parse HEAD)" "${GITHUB_RUN_ID:?}" "${GITHUB_RUN_ATTEMPT:?}"
    shasum -a 256 "$apk" "$testapk"
    "${target[@]}" shell getprop ro.build.fingerprint
} > "$results/source-receipt.txt"
product=$("$ANDROID_HOME/build-tools/36.0.0/aapt2" dump packagename "$apk")
testid=$("$ANDROID_HOME/build-tools/36.0.0/aapt2" dump packagename "$testapk")
[[ "$product" == io.weave.client.next && "$testid" == "$product.test" ]]
"${target[@]}" install "$apk"
"${target[@]}" install "$testapk"
component="$testid/androidx.test.runner.AndroidJUnitRunner"
python3 tools/verify-android-test-code.py "$adb" "$WEAVE_TEST_ADB_PORT" "$serial" "$results" "$product" "$testid"
run_case() {
    label=$1
    id=$2
    printf "%s\n" "$id" > "$results/$label.case"
    "${target[@]}" shell dumpsys window windows > "$results/$label.before-windows.txt"
    "${target[@]}" shell am instrument -w -r -e captureUi true -e isolatedLocalHistoryTest true \
        -e class "$id" "$component" > "$results/$label.instrumentation.txt" 2>&1
    "${target[@]}" shell dumpsys window windows > "$results/$label.after-windows.txt"
    grep -Fx "OK (1 test)" "$results/$label.instrumentation.txt"
    awk '/^INSTRUMENTATION_STATUS_CODE: 1\r?$/ {s++}
        /^INSTRUMENTATION_STATUS_CODE: 0\r?$/ {p++}
        /^INSTRUMENTATION_STATUS_CODE: -/ {bad++}
        END {exit !(s == 1 && p == 1 && !bad)}' "$results/$label.instrumentation.txt"
}
run_case connection-actions 'io.weave.client.ui.DeviceFeedbackUiTest#connectionActionsAreContextualAndNotSettingsNavigation'
"${target[@]}" pull "/sdcard/Android/data/$product/files/qa/rc108/after-connection-actions.png" "$results/connection-actions.png"
run_case link-history 'io.weave.client.ui.LinkHistoryUiTest#disabledToPopulatedToClearedToDisabledViaRealControls'
"${target[@]}" exec-out run-as "$product" cat cache/weave-local-link-history.png > "$results/link-history.png"
run_case graphite-segments 'io.weave.client.ui.WeaveThemeVisualTest#graphiteFocusAndSelectionOutlinesContrastWithTheirSurfaces'
"${target[@]}" pull "/sdcard/Android/data/$product/files/qa/graphite-segments.png" "$results/graphite-segments.png"
for img in connection-actions link-history graphite-segments; do
    [[ $(file -b "$results/$img.png") == "PNG image data"* ]]
    shasum -a 256 "$results/$img.png"
done > "$results/screenshots.sha256"
# Screens require independent raw inspection. A successful workflow alone is not visual acceptance.
