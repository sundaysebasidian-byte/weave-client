#!/usr/bin/env bash
set -euo pipefail
umask 077
cd "$(git rev-parse --show-toplevel)"
p=tools/weave-public-upgrade-pilot
python3 "$p/pilot.py" host-preflight
# Bind every emulator-side ADB client to the same task-owned local smart socket.
# Clear inherited alternative destinations/serials inside this task process only.
unset ADB_SERVER_SOCKET ANDROID_ADB_SERVER_ADDRESS ANDROID_SERIAL
export ANDROID_ADB_SERVER_PORT=5041
export ADB_MDNS_AUTO_CONNECT=''
[[ -n "$RUNNER_TEMP" && -n "$ANDROID_HOME" && -d "$RUNNER_TEMP" ]]
# No sudo, ACL, groups, /dev writes, system service changes, nested or software fallback.
# SDK setup only after the standard user's existing KVM access was checked.
sdk="$ANDROID_HOME"
em="$sdk/emulator/emulator"
adb="$sdk/platform-tools/adb"
tools="$sdk/build-tools/36.0.0"
sdkmanager --sdk_root="$sdk" emulator platform-tools "build-tools;36.0.0" "system-images;android-36;google_apis;x86_64"
[[ -x "$em" && -x "$adb" && -x "$tools/aapt2" && -f "$tools/lib/apksigner.jar" ]]
work="$(mktemp -d "$RUNNER_TEMP/weave-public-pilot.XXXXXXXX")"
out="$RUNNER_TEMP/weave-public-pilot-receipts"
mkdir -m 700 "$out"
epid=''
adb_owned=0
cleanup() {
  local rc=$?
  trap - EXIT
  if [[ -n "$epid" ]]; then
    # Only the exact task-started PID and ADB emulator endpoint are stopped.
    if kill -0 "$epid" 2>/dev/null; then
      "$adb" -P 5041 -s emulator-5580 emu kill >/dev/null 2>&1 || true
      kill "$epid" 2>/dev/null || true
    fi
    wait "$epid" 2>/dev/null || true
  fi
  if [[ "$adb_owned" == 1 ]]; then "$adb" -P 5041 kill-server >/dev/null 2>&1 || true; fi
  if [[ "$rc" != 0 && -f "$work/emulator.log" ]]; then
    tail -80 "$work/emulator.log" > "$out/emulator-failure-tail.txt"
  fi
  exit "$rc"
}
trap cleanup EXIT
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
"$em" -accel-check 2>&1 | tee "$out/acceleration.txt"
grep -Eq '^KVM \(version [0-9]+\) is installed and usable\.$' "$out/acceleration.txt"
# The only APK inputs are already published; no credentials, draft assets or new candidates.
base=https://github.com/sundaysebasidian-byte/weave-client/releases/download
curl --fail --silent --show-error --location --max-redirs 3 --proto '=https' --proto-redir '=https' \
  --connect-timeout 20 --max-time 120 --max-filesize 24000000 \
  "$base/weave-next-v0.8.26/Weave-Next-0.8.26-build194-arm64-v8a.apk" -o "$work/old.apk"
curl --fail --silent --show-error --location --max-redirs 3 --proto '=https' --proto-redir '=https' \
  --connect-timeout 20 --max-time 120 --max-filesize 24000000 \
  "$base/weave-next-v0.8.27/Weave-Next-0.8.27-build195-arm64-v8a.apk" -o "$work/new.apk"
python3 "$p/pilot.py" static --old "$work/old.apk" --new "$work/new.apk" --tools "$tools" | tee "$out/static.json"
# Refuse port collisions before starting any owned process.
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
"$adb" -P 5041 --one-device weave-isolated-no-usb start-server
adb_owned=1
printf 'no\n' | avdmanager create avd -n weave-public-pilot -k "system-images;android-36;google_apis;x86_64"
"$em" @weave-public-pilot -port 5580 -accel on -no-window -no-audio -no-boot-anim \
  -no-snapshot -no-metrics -gpu lavapipe -memory 3072 -show-kernel -camera-back none -camera-front none \
  > "$work/emulator.log" 2>&1 &
epid=$!
# Each read is isolated to the exact emulated serial. Time limit bounds an unavailable guest.
deadline=$((SECONDS+840))
while (( SECONDS < deadline )); do
  kill -0 "$epid"
  if [[ "$(timeout 10 "$adb" -P 5041 -s emulator-5580 shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)" == 1 ]]; then break; fi
  sleep 5
done
(( SECONDS < deadline ))
python3 "$p/pilot.py" run --old "$work/old.apk" --new "$work/new.apk" --tools "$tools" \
  --adb "$adb" --receipt "$out/public-ui" | tee "$out/native.json"
