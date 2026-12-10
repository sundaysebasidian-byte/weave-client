#!/usr/bin/env bash
# Exact provider-picker checks for the fresh, explicitly managed acceptance app.
set -euo pipefail

root=$(cd "$(dirname "$0")/.." && pwd)
serial=${1:?Pass the serial of an isolated CI emulator}
[[ ${WEAVE_ISOLATED_EMULATOR:-} == 1 && $serial == emulator-* ]]
adb="${ANDROID_HOME:?Android SDK is required}/platform-tools/adb"
port=${WEAVE_TEST_ADB_PORT:?Use the dedicated emulator ADB server}
target=("$adb" -P "$port" -s "$serial")
[[ $("${target[@]}" shell getprop ro.kernel.qemu | tr -d '\r') == 1 ]]
guest_serial=$("${target[@]}" shell getprop ro.serialno | tr -d '\r')
[[ -n $guest_serial && $guest_serial != unknown ]]
abi=$("${target[@]}" shell getprop ro.product.cpu.abi | tr -d '\r')
case "$abi" in arm64-v8a|x86_64) ;; *) echo 'Unsupported acceptance emulator ABI' >&2; exit 1 ;; esac

# Same build type, but the acceptance namespace is intentionally different.
(cd "$root" && ./gradlew --no-daemon --no-configuration-cache -PweaveDeviceTest=true \
  :app:assembleDebug :app:assembleDebugAndroidTest)
product_apk="$root/app/build/outputs/apk/debug/app-$abi-debug.apk"
test_apk="$root/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk"
aapt2="$ANDROID_HOME/build-tools/36.0.0/aapt2"
product_id=io.weave.client.next.acceptance
test_id="$product_id.test"
[[ $("$aapt2" dump packagename "$product_apk") == "$product_id" ]]
[[ $("$aapt2" dump packagename "$test_apk") == "$test_id" ]]

# The outer runner destroys this disposable guest. Never enable flight mode on a device.
"${target[@]}" shell cmd connectivity airplane-mode enable
[[ $("${target[@]}" shell settings get global airplane_mode_on | tr -d '\r') == 1 ]]
[[ -z $("${target[@]}" shell ip -4 route show default | tr -d '\r') ]]
[[ -z $("${target[@]}" shell ip -6 route show default | tr -d '\r') ]]
# This fixture must not replace even an earlier acceptance install.
[[ -z $("${target[@]}" shell pm path "$product_id" | tr -d '\r') ]]
[[ -z $("${target[@]}" shell pm path "$test_id" | tr -d '\r') ]]
# The ordinary test APK owned this fixture provider earlier in the same disposable job.
# It is no longer needed; remove only that test APK before claiming the acceptance authority.
ordinary_test_id=io.weave.client.next.test
if [[ -n $("${target[@]}" shell pm path "$ordinary_test_id" | tr -d '\r') ]]; then
  "${target[@]}" uninstall "$ordinary_test_id" | grep -Fx Success
fi
[[ -z $("${target[@]}" shell pm path "$ordinary_test_id" | tr -d '\r') ]]
"${target[@]}" install "$product_apk"
"${target[@]}" install "$test_apk"

component="$test_id/androidx.test.runner.AndroidJUnitRunner"
"${target[@]}" shell pm list instrumentation "$product_id" | tr -d '\r' |
  grep -Fx "instrumentation:$component (target=$product_id)"
results=${WEAVE_TEST_RESULTS:-"$root/app/build/reports/storage-integration"}
mkdir -p "$results/backup-picker-readiness"
WEAVE_ISOLATED_BACKUP_FIXTURE=1 python3 "$root/tools/verify-android-test-code.py" "$adb" "$port" "$serial" "$results/backup-picker-readiness" "$product_id" "$test_id"

# The real system notification fixture requires an offline API 36 acceptance APK.
# Check the runner explicitly and grant only this fresh disposable package permission.
[[ $("${target[@]}" shell getprop ro.build.version.sdk | tr -d '\r') == 36 ]]
[[ $("${target[@]}" shell getprop ro.hardware | tr -d '\r') == ranchu ]]
"${target[@]}" shell pm grant "$product_id" android.permission.POST_NOTIFICATIONS
chooser_suite=io.weave.client.ui.ConnectedNotificationChooserTest
chooser_case=systemActionOpensChooserOnceOnColdActivityAndWarmDelivery
"${target[@]}" shell am instrument -w -r -e class "$chooser_suite#$chooser_case" \
  -e weaveOfflineChooser 1 "$component" > "$results/notification-chooser.txt" 2>&1
grep -Fx 'OK (1 test)' "$results/notification-chooser.txt"
awk -v suite="$chooser_suite" -v method="$chooser_case" '
  { sub(/\r$/, "") }
  /^INSTRUMENTATION_STATUS: class=/ { cls = substr($0, index($0, "=") + 1) }
  /^INSTRUMENTATION_STATUS: test=/ { name = substr($0, index($0, "=") + 1) }
  /^INSTRUMENTATION_STATUS_CODE:/ {
    if (cls != suite || name != method) bad++
    else if ($2 == 1) starts++
    else if ($2 == 0) passes++
    else bad++
    cls = name = ""
  }
  END { exit !(bad == 0 && starts == 1 && passes == 1) }
' "$results/notification-chooser.txt"

prefix=io.weave.client.ui.BackupDocumentPickerIntegrationTest
a=retiringTheOwnerDuringRealProviderOpenDoesNotReadOrPublish
b=truncatedResultLeavesRecordsUntouchedAndASecondPickerSelectionPreviews
"${target[@]}" shell am instrument -w -r -e class "$prefix#$a,$prefix#$b" \
  -e weaveDedicatedBackupSerial "$guest_serial" "$component" > "$results/backup-picker.txt" 2>&1
grep -Fx "OK (2 tests)" "$results/backup-picker.txt"
awk -v a="$a" -v b="$b" -v suite="$prefix" '
  { sub(/\r$/, "") }
  /^INSTRUMENTATION_STATUS: class=/ { cls = substr($0, index($0, "=") + 1) }
  /^INSTRUMENTATION_STATUS: test=/ { method = substr($0, index($0, "=") + 1) }
  /^INSTRUMENTATION_STATUS_CODE:/ {
    if (cls != suite || (method != a && method != b)) bad++
    else if ($2 == 1) starts[method]++
    else if ($2 == 0) passes[method]++
    else bad++
    cls = method = ""
  }
  END { exit !(bad == 0 && starts[a] == 1 && starts[b] == 1 && passes[a] == 1 && passes[b] == 1) }
' "$results/backup-picker.txt"
