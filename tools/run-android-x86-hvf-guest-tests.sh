#!/usr/bin/env bash
# Internal child only; actual owner, port, token and cleanup retained by Python parent.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_OS:-} == macOS && $(uname -m) == x86_64 &&
   ${GITHUB_REPOSITORY:-} == sundaysebasidian-byte/weave-client && ${GITHUB_REPOSITORY_ID:-} == 1335945585 &&
   ${GITHUB_REPOSITORY_OWNER_ID:-} == 292981763 && ${GITHUB_EVENT_NAME:-} == pull_request &&
   ${GITHUB_REF:-} == refs/pull/292/merge && ${GITHUB_HEAD_REF:-} == ux/android-daily-0.8.37-b205-1229 &&
   ${GITHUB_RUN_ATTEMPT:-} == 1 && ${WEAVE_HVF_EMULATOR_OWNER:-} =~ ^[1-9][0-9]*:[1-9][0-9]*:[0-9a-f]{64}$ ]]
[[ ${WEAVE_HVF_EMULATOR_OWNER%%:*} == "$WEAVE_TEST_EMULATOR_PID" ]]
adb="$ANDROID_HOME/platform-tools/adb"
results="$WEAVE_TEST_RESULTS"
[[ -d "$results" && ! -L "$results" && -f "$results/owned-host-start.json" ]]
python3 tools/wait-android-ready.py emulator-5580 "$results/neutral-settings.txt" | tee "$results/guest-readiness.txt"
target=("$adb" -P 5041 -s emulator-5580)
# No translated ARM runtime or API fallback. Real native primary ABI and Android 17.
[[ $("${target[@]}" shell getprop ro.kernel.qemu | tr -d '\r') == 1 ]]
[[ $("${target[@]}" shell getprop ro.product.cpu.abi | tr -d '\r') == x86_64 ]]
[[ $("${target[@]}" shell getprop ro.build.version.sdk | tr -d '\r') == 37 ]]
"$adb" -P 5041 devices | tee "$results/adb-devices.txt"
[[ $(awk '$2=="device"{print $1}' "$results/adb-devices.txt") == emulator-5580 ]]
for package in io.weave.client.next io.weave.client.next.test io.weave.client.next.acceptance io.weave.client.next.acceptance.test; do
  [[ -z $("${target[@]}" shell pm path "$package" | tr -d '\r') ]]
done
{
  printf 'primary-ABI=x86_64\nsdk=37\nemulator=1\nneutral-system-UI=PASS\n'
  printf 'emulator_owner=%s\nmain_pid=%s\n' "$WEAVE_HVF_EMULATOR_OWNER" "$WEAVE_TEST_EMULATOR_PID"
} > "$results/guest-identity.txt"
bash tools/test-android-storage.sh emulator-5580
# Preserve the original storage suite's exact historical roster and true terminal passes.
python3 tools/verify-android-storage-roster.py tools/android-storage-test-roster.txt "$results/instrumentation.txt"
storage_expected=$(wc -l < tools/android-storage-test-roster.txt)
grep -Fx "OK ($storage_expected tests)" "$results/instrumentation.txt"
awk -v expected="$storage_expected" '
  /^INSTRUMENTATION_STATUS_CODE: 1\r?$/ { started++ }
  /^INSTRUMENTATION_STATUS_CODE: 0\r?$/ { passed++ }
  /^INSTRUMENTATION_STATUS_CODE: -[0-9]+\r?$/ { unsuccessful++ }
  END { exit !(started == expected && passed == expected && unsuccessful == 0) }
' "$results/instrumentation.txt"
kill -0 "$WEAVE_TEST_EMULATOR_PID"
# The ordinary shipping script already gates routing/import/quality/benchmark evidence/VPN/picker.
printf 'X86_64 same-run ordinary and picker native regression completed; signed release not installed.\n' \
  > "$results/native-scope.txt"
