#!/usr/bin/env bash
# Temporary: boots a disposable emulator and photographs the screens listed in UiShotsTest.
set -uo pipefail
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$PATH"
out="$RUNNER_TEMP/shots"; logs="$RUNNER_TEMP/shot-logs"; mkdir -p "$out" "$logs"
avd=$(command -v avdmanager || echo "$ANDROID_HOME/cmdline-tools/latest/bin/avdmanager")
export ANDROID_AVD_HOME="$RUNNER_TEMP/avds"; mkdir -p "$ANDROID_AVD_HOME"
echo no | "$avd" create avd -n shots -k "system-images;android-36;google_apis;x86_64" >/dev/null
printf 'hw.lcd.width=1080\nhw.lcd.height=2400\nhw.lcd.density=420\nhw.keyboard=yes\ndisk.dataPartition.size=6G\n' >> "$ANDROID_AVD_HOME/shots.avd/config.ini"
pkg=io.weave.client.next
run=$pkg.test/androidx.test.runner.AndroidJUnitRunner
names=$(grep -oE 'Shot\("[0-9][^"]*' app/src/androidTest/java/io/weave/client/ui/UiShotsTest.kt | cut -d'"' -f2)
read -r tag palette locale font size density only < <(grep "^$ONLY_TAG " .github/ui-shots.txt)

./gradlew --stop >/dev/null 2>&1; pkill -9 java; free -m
start() {
  [ -f "$logs/emulator.log" ] && { sudo dmesg | grep -iE 'qemu|oom|killed' | tail -5; free -m | head -2; } | tee -a "$out/kernel.txt"
  pkill -9 qemu; pkill -9 crashpad; adb kill-server; rm -f "$ANDROID_AVD_HOME"/shots.avd/*.lock; sleep 2
  emulator @shots -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -memory 4096 -cores 4 >>"$logs/emulator.log" 2>&1 &
  timeout 240 adb wait-for-device shell 'while [[ -z $(getprop sys.boot_completed) ]]; do sleep 2; done' || return 1
  sleep 20
  for package in com.google.android.googlequicksearchbox com.google.android.apps.wellbeing com.android.vending; do timeout 20 adb shell pm disable-user $package; done
  timeout 20 adb shell svc power stayon true; timeout 20 adb shell input keyevent 82
  timeout 20 adb shell settings put global window_animation_scale 0; timeout 20 adb shell settings put global transition_animation_scale 0
  timeout 180 adb install -r app/build/outputs/apk/debug/app-x86_64-debug.apk && timeout 120 adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk || return 1
}

if [[ "$palette" == TESTS ]]; then
  start; n=0
  for class in ${locale//,/ }; do
    ( sleep 100; { echo "== $class at 100s"; adb get-state; adb shell pidof $pkg; adb shell top -b -n1 -m 8; adb logcat -d -t 150; pid=$(adb shell pidof $pkg); adb root; sleep 3; adb shell debuggerd -j $pid | grep -A45 '"main"\|InstrumentationThr\|Instr:' | head -160; } >> "$out/$tag-hang.txt" 2>&1 ) < /dev/null & hang=$!
    for try in 1; do
      timeout 150 adb shell am instrument -w -r -e weaveIsolatedEmulator 1 -e class io.weave.client.ui.$class $run > "$logs/one.txt" 2>&1 < /dev/null
      grep -q 'INSTRUMENTATION_CODE' "$logs/one.txt" && break
      echo "== $class lost" >> "$out/$tag-lost.txt"; timeout 20 adb shell am force-stop $pkg || start < /dev/null
    done
    kill $hang 2>/dev/null; cat "$logs/one.txt" >> "$out/$tag-full.txt"
  done
  exit 0
fi

for boot in 1 2 3 4 5; do
  left=""
  for name in $names; do
    wanted=no; [[ -z "$only" ]] && wanted=yes
    for prefix in ${only//+/ }; do [[ "$name" == "$prefix"* ]] && wanted=yes; done
    [[ $wanted == yes && ! -s "$out/$tag/$name.webp" ]] && left="$left+$name"
  done
  [[ -z "$left" ]] && break
  echo "boot $boot: $left"; start || continue
  {
  adb shell settings put global sysui_demo_allowed 1
  adb shell wm size "$size"; adb shell wm density "$density"; adb shell settings put system font_scale "$font"
  adb shell cmd locale set-app-locales $pkg --locales "$locale"
  adb shell cmd uimode night "$([[ $palette == *DARK* ]] && echo yes || echo no)"
  sleep 4
  adb shell am broadcast -a com.android.systemui.demo -e command enter
  adb shell am broadcast -a com.android.systemui.demo -e command clock -e hhmm 0941
  adb shell am broadcast -a com.android.systemui.demo -e command notifications -e visible false
  adb shell am broadcast -a com.android.systemui.demo -e command battery -e level 100 -e plugged false
  } >/dev/null
  # A software-rendered guest can die midway, so finished pictures are brought over as they appear.
  ( while sleep 6; do timeout 20 adb pull "/sdcard/Android/data/$pkg/files/shots/$tag" "$logs/pulled" >/dev/null 2>&1
      mkdir -p "$out/$tag"; find "$logs/pulled" -size 0 -delete; ls -t "$logs/pulled/$tag" "$logs/pulled" 2>/dev/null | grep webp | tail -n +2 | sort -u | while read -r f; do
        cp -n "$logs/pulled/$tag/$f" "$out/$tag/" 2>/dev/null || cp -n "$logs/pulled/$f" "$out/$tag/" 2>/dev/null; done; done ) & puller=$!
  timeout 480 adb shell am instrument -w -r -e class io.weave.client.ui.UiShotsTest -e palette "$palette" -e tag "$tag" -e locale "$locale" -e only "${left#+}" $run > "$logs/$tag-$boot.log" 2>&1
  kill $puller; cp "$logs/$tag-$boot.log" "$out/$tag-full-$boot.txt"
  mkdir -p "$out/$tag"; timeout 60 adb pull "/sdcard/Android/data/$pkg/files/shots/$tag" "$out/" >/dev/null 2>&1
done
cp "$logs/emulator.log" "$out/"
timeout 10 adb emu kill || pkill -9 qemu || true
