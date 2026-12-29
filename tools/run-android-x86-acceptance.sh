#!/usr/bin/env bash
# Only an exact owner GitHub hosted x86_64 acceptance job, never a personal device.
set -euo pipefail
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_OS:-} == Linux && $(uname -m) == x86_64 && $(id -u) -ne 0 ]]
[[ ${GITHUB_REPOSITORY:-} == sundaysebasidian-byte/weave-client &&
   ${GITHUB_REPOSITORY_ID:-} == 1335945585 && ${GITHUB_REPOSITORY_OWNER_ID:-} == 292981763 &&
   ${GITHUB_EVENT_NAME:-} == pull_request && ${GITHUB_HEAD_REF:-} == ux/android-daily-* ]]
root=$(cd "$(dirname "$0")/.." && pwd)
cd "$root"
runner=$RUNNER_TEMP
[[ "$runner" == /* && -d "$runner" && ! -L "$runner" ]]
export ANDROID_USER_HOME="$runner/weave-x86-android-user"
export ANDROID_EMULATOR_HOME="$runner/weave-x86-android-emulator"
export ANDROID_AVD_HOME="$runner/weave-x86-avds"
export ANDROID_ADB_SERVER_PORT=5041 ADB_MDNS_AUTO_CONNECT=''
export WEAVE_ISOLATED_EMULATOR=1 WEAVE_TEST_ADB_PORT=5041 WEAVE_HOSTED_SLOW_TIMING=1
export WEAVE_TEST_BOOT_TIMEOUT=840 WEAVE_TEST_STOCK_LAUNCHER=com.google.android.apps.nexuslauncher
export WEAVE_TEST_RESULTS="$runner/weave-x86-results"
export WEAVE_PREBUILT_X86_PICKER_DIR="$runner/weave-x86-picker"
results=$WEAVE_TEST_RESULTS
[[ -d "$results" && ! -L "$results" && ! -e "$results/stage.json" ]]
for dir in "$ANDROID_USER_HOME" "$ANDROID_EMULATOR_HOME" "$ANDROID_AVD_HOME"; do
  [[ ! -e "$dir" && ! -L "$dir" ]]; mkdir -m 700 "$dir"
done
adb="$ANDROID_HOME/platform-tools/adb"
emulator="$ANDROID_HOME/emulator/emulator"
avdmanager=$(command -v avdmanager)
[[ -x "$adb" && -x "$emulator" && -x "$avdmanager" ]]
# This gate never modifies runner KVM ACLs or permissions.
[[ -c /dev/kvm && -r /dev/kvm && -w /dev/kvm ]]
"$emulator" -accel-check 2>&1 | tee "$results/acceleration.txt"
grep -Eqi 'KVM.*(is installed and usable|is usable)' "$results/acceleration.txt"
image='system-images;android-37.0;google_apis;x86_64'
python3 - "$ANDROID_HOME" "$results/image-receipt.json" "$image" <<'PY'
import json,pathlib,re,sys,xml.etree.ElementTree as E
sdk=pathlib.Path(sys.argv[1]); out=pathlib.Path(sys.argv[2]); expected=sys.argv[3]
p=sdk/'system-images/android-37.0/google_apis/x86_64/package.xml'
x=E.parse(p).getroot()
local=[n for n in x.iter() if n.tag.rsplit('}',1)[-1]=='localPackage' and n.get('path')==expected]
if len(local)!=1:raise SystemExit('exact installed API37 image absent')
revision=[v.text for n in local[0] if n.tag.rsplit('}',1)[-1]=='revision'
          for v in n if v.tag.rsplit('}',1)[-1]=='major']
if revision!=['8']:raise SystemExit('SDK image revision changed; review required')
props=(sdk/'emulator/source.properties').read_text()
m=re.search(r'^Pkg\.Revision\s*=\s*(\d+)\.(\d+)\.(\d+)(?:\.\d+)?\s*$',props,re.M)
if not m or tuple(map(int,m.groups()))<(37,2,11):raise SystemExit('emulator below image minimum')
with out.open('x') as f:json.dump({'package':expected,'revision':8,'emulator':m.group(0)},f)
PY
python3 tools/verify-android-x86-artifacts.py stage --early "$runner/weave-x86-early" --picker "$WEAVE_PREBUILT_X86_PICKER_DIR" \
  --final "$runner/weave-x86-final" > "$results/stage.json"
# The same-run artifact stage has copied the ordinary pair. No Gradle build in this job.
helper=tools/cleanup-android-hosted-runner.py
ready="$results/emulator-supervisor-ready.json"; done="$results/emulator-supervisor-done.json"
adb_owner=''; emulator_owner=''; supervisor_pid=''
cleanup() {
  local original=$? cleanup_rc=0
  trap - EXIT
  if [[ $original != 0 && -n "$emulator_owner" && -n "$adb_owner" ]]; then
    python3 tools/collect-android-failure.py "$adb" 5041 emulator-5580 "$results" || true
  fi
  if [[ -n "$supervisor_pid" && -z "$emulator_owner" ]]; then
    emulator_owner=$(python3 "$helper" capture-session "$supervisor_pid" "$$" "$ready") || cleanup_rc=1
  fi
  python3 "$helper" cleanup "$adb" "$adb_owner" "$emulator_owner" "$done" \
    | tee "$results/hosted-cleanup.txt" || cleanup_rc=1
  if [[ "$cleanup_rc" == 0 && -n "$emulator_owner" ]]; then wait "$supervisor_pid" 2>/dev/null || true; fi
  printf 'CLEANUP original_exit=%s cleanup_exit=%s\n' "$original" "$cleanup_rc" \
    | tee -a "$results/hosted-cleanup.txt" || cleanup_rc=1
  if [[ $original != 0 ]]; then exit "$original"; fi
  exit "$cleanup_rc"
}
python3 "$helper" assert-empty
trap cleanup EXIT
"$adb" -P 5041 --one-device weave-isolated-no-usb start-server
adb_owner=$(python3 "$helper" capture-adb "$adb")
printf '%s\n' "$adb_owner" > "$results/adb-owner.txt"
name="weave-x86-acceptance"
printf 'no\n' | "$avdmanager" create avd -n "$name" -k "$image"
python3 "$helper" launch "$ready" "$done" -- "$emulator" "@$name" -port 5580 -accel on \
  -no-window -no-audio -no-boot-anim -no-snapshot -no-metrics \
  -gpu swiftshader -memory 3072 -cores 2 -show-kernel -camera-back none -camera-front none \
  > "$results/emulator.log" 2>&1 &
supervisor_pid=$!
emulator_owner=$(python3 "$helper" capture-session "$supervisor_pid" "$$" "$ready")
export WEAVE_TEST_EMULATOR_PID
WEAVE_TEST_EMULATOR_PID=$(python3 "$helper" main-pid "$emulator_owner" "$ready")
printf '%s\n' "$emulator_owner" > "$results/emulator-owner.txt"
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
  printf 'emulator_owner=%s\nmain_pid=%s\n' "$emulator_owner" "$WEAVE_TEST_EMULATOR_PID"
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
[[ "$(python3 "$helper" main-pid "$emulator_owner" "$ready")" == "$WEAVE_TEST_EMULATOR_PID" ]]
# The ordinary shipping script already gates routing/import/quality/benchmark evidence/VPN/picker.
printf 'X86_64 same-run ordinary and picker native regression completed; signed release not installed.\n' \
  > "$results/native-scope.txt"
