#!/usr/bin/env bash
set -euo pipefail
umask 077
cd "$(git rev-parse --show-toplevel)"
p=tools/weave-public-upgrade-pilot
python3 "$p/pilot.py" scope-only
[[ -n "$RUNNER_TEMP" && -n "$ANDROID_HOME" && -d "$RUNNER_TEMP" ]]
out="$RUNNER_TEMP/weave-public-pilot-receipts"
if [[ "${1:-}" == cleanup-only ]]; then
  # Independent always-step fallback. This does not create a guest or grant access.
  [[ ! -L "$out" ]]
  mkdir -p -m 700 "$out"
  [[ -d "$out" && ! -L "$out" ]]
  timeout --kill-after=2s 45s python3 "$p/pilot.py" acl-restore | tee "$out/acl-restore-fallback.json"
  exit
fi
[[ $# == 0 ]]
python3 "$p/pilot.py" scope-preflight
unset ADB_SERVER_SOCKET ANDROID_ADB_SERVER_ADDRESS ANDROID_SERIAL
export ANDROID_ADB_SERVER_PORT=5041
export ADB_MDNS_AUTO_CONNECT=''
sdk="$ANDROID_HOME"
em="$sdk/emulator/emulator"
adb="$sdk/platform-tools/adb"
tools="$sdk/build-tools/36.0.0"
work="$(mktemp -d "$RUNNER_TEMP/weave-public-pilot.XXXXXXXX")"
mkdir -m 700 "$out"
epid=''
# A task-started process is identified by PID and kernel starttime; never signal a reused PID.
epid_start=''
adb_owned=0
proc_status() {
  timeout --kill-after=1s 3s python3 - "$1" <<'PY'
import pathlib,sys
try:
 s=(pathlib.Path("/proc")/sys.argv[1]/"stat").read_text().rsplit(")",1)[1].split()
 print(s[19],s[0])
except FileNotFoundError:
 print("absent")
PY
}
owned_status() {
  local s
  s="$(proc_status "$epid")" || { echo unknown; return; }
  if [[ "$s" == absent ]]; then echo gone
  elif [[ -n "$epid_start" && "${s%% *}" == "$epid_start" ]]; then
    if [[ "${s##* }" == Z ]]; then echo zombie; else echo owned; fi
  else echo unknown
  fi
}
cleanup() {
  local primary=$? failed=0 st='' n
  trap - EXIT
  set +e
  # Bound every external teardown; preserve the actual native test result even when teardown fails.
  if [[ -n "$epid" ]]; then
    st="$(owned_status)"
    if [[ "$st" == owned && "$adb_owned" == 1 ]]; then
      local inv
      inv="$(timeout --kill-after=2s 10s "$adb" -P 5041 devices -l 2>/dev/null)"
      if [[ $? == 0 && "$(printf '%s\n' "$inv" | awk 'NF && $0 !~ /^List of devices/ {print $1}')" == emulator-5580 ]]; then
        timeout --kill-after=2s 10s "$adb" -P 5041 -s emulator-5580 emu kill >/dev/null 2>&1
        [[ $? == 0 ]] || failed=1
      else failed=1
      fi
    fi
    st="$(owned_status)"
    if [[ "$st" == owned ]]; then kill -TERM "$epid" 2>/dev/null || failed=1; fi
    for ((n=0;n<8;n++)); do
      st="$(owned_status)"
      [[ "$st" == owned ]] || break
      sleep 1
    done
    if [[ "$st" == owned ]]; then
      kill -KILL "$epid" 2>/dev/null || failed=1
      for ((n=0;n<4;n++)); do
        st="$(owned_status)"
        [[ "$st" == owned ]] || break
        sleep 1
      done
    fi
    # wait is only legal after gone/zombie verification. Never wait for a live or unknown PID.
    if [[ "$st" == gone || "$st" == zombie ]]; then wait "$epid" 2>/dev/null || true
    else failed=1
    fi
  fi
  if [[ "$adb_owned" == 1 ]]; then
    timeout --kill-after=2s 10s "$adb" -P 5041 kill-server >/dev/null 2>&1
    [[ $? == 0 ]] || failed=1
  fi
  timeout --kill-after=2s 45s python3 "$p/pilot.py" acl-restore > "$out/acl-restore.json"
  [[ $? == 0 ]] || failed=1
  if [[ "$primary" != 0 && -f "$work/emulator.log" ]]; then
    timeout --kill-after=1s 5s tail -80 "$work/emulator.log" > "$out/emulator-failure-tail.txt"
    [[ $? == 0 ]] || failed=1
  fi
  printf '{"primaryExitCode":%d,"cleanupFailure":%d}\n' "$primary" "$failed" | tee "$out/cleanup-result.json"
  [[ $? == 0 ]] || failed=1
  if [[ "$primary" != 0 ]]; then exit "$primary"; fi
  exit "$failed"
}
trap cleanup EXIT
sdkmanager --sdk_root="$sdk" emulator platform-tools "build-tools;36.0.0" "system-images;android-36;google_apis;x86_64"
[[ -x "$em" && -x "$adb" && -x "$tools/aapt2" && -f "$tools/lib/apksigner.jar" ]]
{
  grep -E '^Pkg\.Revision[[:space:]]*=' "$sdk/emulator/source.properties"
  sha256sum "$em"
  grep -E '^Pkg\.Revision[[:space:]]*=|^AndroidVersion\.ApiLevel[[:space:]]*=|^SystemImage\.Abi[[:space:]]*=' \
    "$sdk/system-images/android-36/google_apis/x86_64/source.properties"
  sha256sum "$tools/lib/apksigner.jar" "$tools/aapt2"
} | tee "$out/sdk-metadata.txt"
grep -qx 'Pkg.Revision=37.3.10' "$sdk/emulator/source.properties"
[[ "$(sha256sum "$em" | cut -d' ' -f1)" == 5c48296df39c35bad694a361312e3c9915e47d4061eed475b061c98625599173 ]]
[[ "$(sha256sum "$tools/lib/apksigner.jar" | cut -d' ' -f1)" == 3716d9311e55d2b0918a2fd9d54ba9e406c5f6abeea700b287f11259bc163dec ]]
[[ "$(sha256sum "$tools/aapt2" | cut -d' ' -f1)" == 1a6a396b9cd071f7040071fdd108718cb98c3c9f4960044f373b288993d19eb7 ]]
# Exact already-public pair only. No credentials, draft assets or new candidates.
base=https://github.com/sundaysebasidian-byte/weave-client/releases/download
curl --fail --silent --show-error --location --max-redirs 3 --proto '=https' --proto-redir '=https' \
  --connect-timeout 20 --max-time 120 --max-filesize 24000000 \
  "$base/weave-next-v0.8.26/Weave-Next-0.8.26-build194-arm64-v8a.apk" -o "$work/old.apk"
curl --fail --silent --show-error --location --max-redirs 3 --proto '=https' --proto-redir '=https' \
  --connect-timeout 20 --max-time 120 --max-filesize 24000000 \
  "$base/weave-next-v0.8.27/Weave-Next-0.8.27-build195-arm64-v8a.apk" -o "$work/new.apk"
python3 "$p/pilot.py" static --old "$work/old.apk" --new "$work/new.apk" --tools "$tools" | tee "$out/static.json"
python3 - <<'PY'
import socket
for port in (5041,5580,5581):
    with socket.socket() as s:
        s.bind(("127.0.0.1",port))
PY
export ANDROID_USER_HOME="$work/android-user"
export ANDROID_EMULATOR_HOME="$work/emulator-home"
export ANDROID_AVD_HOME="$work/avd"
mkdir -m 700 "$ANDROID_USER_HOME" "$ANDROID_EMULATOR_HOME" "$ANDROID_AVD_HOME"
adb_owned=1 # port was just checked unused; cleanup also covers a partial start
timeout --kill-after=2s 20s "$adb" -P 5041 --one-device weave-isolated-no-usb start-server
printf 'no\n' | avdmanager create avd -n weave-public-pilot -k "system-images;android-36;google_apis;x86_64"
# Complete all unprivileged SDK/APK/AVD/ADB preparation before one narrowly
# authorized UID-only grant. No grant is retried if access is subsequently lost.
# USER APPROVAL REQUIRED for this one-job UID grant. The source-only candidate has not been executed.
# Grant function fails closed unless exact host scope, expected char-device identity/mode and base ACL.
timeout --kill-after=2s 45s python3 "$p/pilot.py" acl-grant | tee "$out/acl-grant.json"
python3 "$p/pilot.py" host-preflight | tee "$out/host-preflight.json"
if ! timeout --kill-after=2s 20s "$em" -accel-check 2>&1 | tee "$out/acceleration.txt" || \
   ! grep -Eq '^KVM \(version [0-9]+\) is installed and usable\.$' "$out/acceleration.txt"; then
  printf '{"state":"KVM_ACCESSIBLE_UNUSABLE","stage":"before boot"}\n' | tee "$out/accelerator-result.json"
  exit 1
fi
printf '{"state":"KVM_ACCELERATOR_USABLE"}\n' > "$out/accelerator-result.json"
timeout --kill-after=2s 45s python3 "$p/pilot.py" prelaunch-check | tee "$out/prelaunch.json"
"$em" @weave-public-pilot -port 5580 -accel on -no-window -no-audio -no-boot-anim \
  -no-snapshot -no-metrics -gpu lavapipe -memory 3072 -show-kernel -camera-back none -camera-front none \
  > "$work/emulator.log" 2>&1 &
epid=$!
s="$(proc_status "$epid")"
[[ "$s" =~ ^[0-9]+\ [A-Z]$ ]]
epid_start="${s%% *}"
deadline=$((SECONDS+840))
booted=0
pending_checks=0
while (( SECONDS < deadline )); do
  [[ "$(owned_status)" == owned ]]
  if [[ "$(timeout --kill-after=1s 10s "$adb" -P 5041 -s emulator-5580 shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)" == 1 ]]; then
    booted=1
    break
  fi
  # Unexpected loss or absence of actual VM/vCPU FD proof is a hard HOLD.
  # Only exact original denied ACL with already-owned kernel resources may
  # continue the existing guest; never a second grant or new VM.
  timeout --kill-after=2s 45s python3 "$p/pilot.py" boot-pending-check \
    --emulator-pid "$epid" --emulator-start "$epid_start" | tee "$out/boot-pending-last.json"
  pending_checks=$((pending_checks+1))
  sleep 5
done
(( booted == 1 && SECONDS < deadline ))
[[ "$(owned_status)" == owned ]]
# The native test now uses only the already-booted owned guest through isolated
# ADB. Exact original ACL can be accepted only after positive actual KVM
# descriptor and boot proof; other drift is fail-closed.
timeout --kill-after=2s 70s python3 "$p/pilot.py" boot-check --adb "$adb" \
  --emulator-pid "$epid" --emulator-start "$epid_start" --pending-count "$pending_checks" | tee "$out/postboot.json"
python3 "$p/pilot.py" run --old "$work/old.apk" --new "$work/new.apk" --tools "$tools" \
  --adb "$adb" --receipt "$out/public-ui" --emulator-pid "$epid" --emulator-start "$epid_start" --pending-count "$pending_checks" | tee "$out/native.json"
