#!/usr/bin/env bash
# Temporary: boots a disposable emulator and photographs the screens listed in UiShotsTest.
set -uo pipefail
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
out="$RUNNER_TEMP/shots"; logs="$RUNNER_TEMP/shot-logs"; mkdir -p "$out" "$logs"
avd=$(command -v avdmanager || echo "$ANDROID_HOME/cmdline-tools/latest/bin/avdmanager")
export ANDROID_AVD_HOME="$RUNNER_TEMP/avds"; mkdir -p "$ANDROID_AVD_HOME"
echo no | "$avd" create avd -n shots -k "system-images;android-36;google_apis;x86_64" >/dev/null
printf 'hw.lcd.width=1080\nhw.lcd.height=2400\nhw.lcd.density=420\nhw.keyboard=yes\ndisk.dataPartition.size=6G\n' >> "$ANDROID_AVD_HOME/shots.avd/config.ini"
emulator @shots -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -memory 4096 -cores 4 >"$logs/emulator.log" 2>&1 &
timeout 240 adb wait-for-device shell 'while [[ -z $(getprop sys.boot_completed) ]]; do sleep 2; done' || { tail -30 "$logs/emulator.log"; exit 1; }
sleep 15
adb shell svc power stayon true; adb shell input keyevent 82
adb shell settings put global window_animation_scale 0; adb shell settings put global transition_animation_scale 0
adb install -r app/build/outputs/apk/debug/app-x86_64-debug.apk && adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
pkg=io.weave.client.next
adb shell settings put global sysui_demo_allowed 1
while read -r tag palette locale font size density only; do
  [[ -z "$tag" ]] && continue
  [[ -n "${ONLY_TAG:-}" && "$tag" != "$ONLY_TAG" ]] && continue
  {
  adb shell wm size "$size"; adb shell wm density "$density"; adb shell settings put system font_scale "$font"
  adb shell cmd locale set-app-locales $pkg --locales "$locale"
  adb shell cmd uimode night "$([[ $palette == *DARK* ]] && echo yes || echo no)"
  sleep 4
  adb shell am broadcast -a com.android.systemui.demo -e command enter
  adb shell am broadcast -a com.android.systemui.demo -e command clock -e hhmm 0941
  adb shell am broadcast -a com.android.systemui.demo -e command notifications -e visible false
  adb shell am broadcast -a com.android.systemui.demo -e command battery -e level 100 -e plugged false
  } </dev/null >/dev/null
  adb logcat -v time > "$out/$tag-logcat.txt" </dev/null & lc=$!
  timeout 300 adb shell am instrument -w -r -e class io.weave.client.ui.UiShotsTest -e palette "$palette" -e tag "$tag" -e locale "$locale" ${only:+-e only "$only"} \
    $pkg.test/androidx.test.runner.AndroidJUnitRunner < /dev/null > "$logs/$tag.log" 2>&1
  tail -3 "$logs/$tag.log"; cp "$logs/$tag.log" "$out/$tag-full.txt"; kill $lc; tail -c 400000 "$out/$tag-logcat.txt" > "$out/$tag-tail.txt"; rm "$out/$tag-logcat.txt"; ps aux | grep -i qemu | head -3 > "$out/$tag-ps.txt"
  timeout 60 adb pull "/sdcard/Android/data/$pkg/files/shots/$tag" "$out/" >/dev/null </dev/null
  grep -A6 -E '^INSTRUMENTATION_STATUS: stack=|^OK|^Tests run|INSTRUMENTATION_RESULT' "$logs/$tag.log" | head -400 > "$out/$tag.txt"
  timeout 20 adb logcat -d -b crash </dev/null | tail -60 > "$out/$tag-crash.txt"
done < .github/ui-shots.txt
cp "$logs/emulator.log" "$out/"; cp -r "$ANDROID_AVD_HOME"/shots.avd/*.log "$out/" 2>/dev/null; timeout 10 adb emu kill || pkill -9 qemu || true
