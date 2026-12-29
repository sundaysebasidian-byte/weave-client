#!/usr/bin/env bash
# Only an exact owner GitHub hosted x86_64 acceptance job, never a personal device.
set -euo pipefail
phase=host-scope
hold() { printf 'X86_NATIVE_PREFLIGHT_HOLD phase=%s reason=%s\n' "$phase" "$1" >&2; if [[ ${preflight_log_open:-0} == 1 ]]; then printf 'X86_NATIVE_PREFLIGHT_HOLD phase=%s reason=%s\n' "$phase" "$1" >&3; fi; exit 1; }
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_OS:-} == Linux && $(uname -m) == x86_64 && $(id -u) -ne 0 ]] || hold "host runtime or UID"
[[ ${GITHUB_REPOSITORY:-} == sundaysebasidian-byte/weave-client &&
   ${GITHUB_REPOSITORY_ID:-} == 1335945585 && ${GITHUB_REPOSITORY_OWNER_ID:-} == 292981763 &&
   ${GITHUB_EVENT_NAME:-} == pull_request && ${GITHUB_HEAD_REF:-} == ux/android-daily-* ]] || hold "repository/event scope"
root=$(cd "$(dirname "$0")/.." && pwd)
cd "$root"
phase=runner-temp
runner=$RUNNER_TEMP
[[ "$runner" == /* && -d "$runner" && ! -L "$runner" ]] || hold "private runner root"
export ANDROID_USER_HOME="$runner/weave-x86-android-user"
export ANDROID_EMULATOR_HOME="$runner/weave-x86-android-emulator"
export ANDROID_AVD_HOME="$runner/weave-x86-avds"
export ANDROID_ADB_SERVER_PORT=5041 ADB_MDNS_AUTO_CONNECT=''
export WEAVE_ISOLATED_EMULATOR=1 WEAVE_TEST_ADB_PORT=5041 WEAVE_HOSTED_SLOW_TIMING=1
export WEAVE_TEST_BOOT_TIMEOUT=840 WEAVE_TEST_STOCK_LAUNCHER=com.google.android.apps.nexuslauncher
export WEAVE_TEST_RESULTS="$runner/weave-x86-results"
export WEAVE_PREBUILT_X86_PICKER_DIR="$runner/weave-x86-picker"
results=$WEAVE_TEST_RESULTS
phase=results
[[ -d "$results" && ! -L "$results" && ! -e "$results/stage.json" ]] || hold "fresh result root"
test ! -e "$results/native-preflight.txt" && test ! -L "$results/native-preflight.txt" || hold "fresh preflight report"
umask 077
exec 3>> "$results/native-preflight.txt"
preflight_log_open=1
trap 'rc=$?; printf "X86_NATIVE_PREFLIGHT_EXIT phase=%s exit=%s\n" "$phase" "$rc" >&3; exit "$rc"' ERR
printf "phase=%s\n" "$phase" >&3
phase=private-roots
printf "phase=%s\n" "$phase" >&3
for dir in "$ANDROID_USER_HOME" "$ANDROID_EMULATOR_HOME" "$ANDROID_AVD_HOME"; do
  [[ ! -e "$dir" && ! -L "$dir" ]] || hold "owned directory already exists"; mkdir -m 700 "$dir"
done
phase=sdk-tools
printf "phase=%s\n" "$phase" >&3
adb="$ANDROID_HOME/platform-tools/adb"
emulator="$ANDROID_HOME/emulator/emulator"
avdmanager=$(command -v avdmanager) || hold "avdmanager unavailable"
[[ -x "$adb" && -x "$emulator" && -x "$avdmanager" ]] || hold "SDK executable missing"
# This gate never modifies runner KVM ACLs or permissions.
phase=kvm-immediately-before-native
printf "phase=%s\n" "$phase" >&3
[[ -c /dev/kvm && -r /dev/kvm && -w /dev/kvm ]] || hold "effective nonroot KVM access lost"
python3 - <<'PY_KVM_NOW' 2>&1 | tee -a "$results/native-preflight.txt"
import fcntl, os, stat
p='/dev/kvm'; before=os.lstat(p)
if os.getuid()==0 or not stat.S_ISCHR(before.st_mode) or not os.access(p,os.R_OK|os.W_OK):
    raise SystemExit("fresh nonroot KVM capability gate denied")
fd=os.open(p,os.O_RDWR|os.O_CLOEXEC|os.O_NOFOLLOW)
try:
    after=os.fstat(fd)
    if (before.st_dev,before.st_ino,before.st_rdev)!=(after.st_dev,after.st_ino,after.st_rdev) or not stat.S_ISCHR(after.st_mode):
        raise SystemExit("KVM identity drift")
    if fcntl.ioctl(fd,0xAE00)!=12:raise SystemExit("KVM API12 missing")
    vm=fcntl.ioctl(fd,0xAE01,0)
    if type(vm) is not int or vm<0:raise SystemExit("KVM VM creation failed")
    os.close(vm)
    print("fresh same-device nonroot KVM API12/createVM PASS; no permission mutation")
finally:os.close(fd)
PY_KVM_NOW
phase=acceleration
printf "phase=%s\n" "$phase" >&3
"$emulator" -accel-check 2>&1 | tee "$results/acceleration.txt"
grep -Eqi 'KVM.*(is installed and usable|is usable)' "$results/acceleration.txt"
phase=image
printf "phase=%s\n" "$phase" >&3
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
phase=artifact-stage
printf "phase=%s\n" "$phase" >&3
python3 tools/verify-android-x86-artifacts.py stage --early "$runner/weave-x86-early" --picker "$WEAVE_PREBUILT_X86_PICKER_DIR" \
  --final "$runner/weave-x86-final" > "$results/stage.json"
# The same-run artifact stage has copied the ordinary pair. No Gradle build in this job.
printf "X86_NATIVE_PREFLIGHT_PASS\n" >&3
trap - ERR
exec 3>&-
preflight_log_open=0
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
