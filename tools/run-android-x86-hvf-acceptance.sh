#!/usr/bin/env bash
# Only PR292 standard GitHub Intel HVF acceptance, never a personal device.
set -euo pipefail
phase=host-scope
hold() { printf 'X86_NATIVE_PREFLIGHT_HOLD phase=%s reason=%s\n' "$phase" "$1" >&2; if [[ ${preflight_log_open:-0} == 1 ]]; then printf 'X86_NATIVE_PREFLIGHT_HOLD phase=%s reason=%s\n' "$phase" "$1" >&3; fi; exit 1; }
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_OS:-} == macOS && $(uname -m) == x86_64 && $(id -u) -ne 0 ]] || hold "host runtime or UID"
[[ ${GITHUB_REPOSITORY:-} == sundaysebasidian-byte/weave-client &&
   ${GITHUB_REPOSITORY_ID:-} == 1335945585 && ${GITHUB_REPOSITORY_OWNER_ID:-} == 292981763 &&
   ${GITHUB_EVENT_NAME:-} == pull_request && ${GITHUB_HEAD_REF:-} == ux/android-daily-0.8.37-b205-1229 && ${GITHUB_REF:-} == refs/pull/292/merge && ${GITHUB_RUN_ATTEMPT:-} == 1 ]] || hold "repository/event scope"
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
# This host gate never modifies KVM, hypervisor or host permission.
phase=acceleration-hvf
printf "phase=%s\n" "$phase" >&3
python3 tools/run-hosted-intel-hvf-guest.py preflight "$emulator" "$results" | tee -a "$results/native-preflight.txt"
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
# Use only the same-run authenticated artifacts; no Gradle build or signer here.
printf 'no\n' | "$avdmanager" create avd -n weave-x86-acceptance -k "$image"
python3 tools/run-hosted-intel-hvf-guest.py run "$adb" "$emulator" "$results" -- bash tools/run-android-x86-hvf-guest-tests.sh
