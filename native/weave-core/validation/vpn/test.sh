#!/usr/bin/env bash
# Test-only package signed with a temporary key and installed only on this AVD.
set -euo pipefail
[[ "$GITHUB_ACTIONS" == true && "$ANDROID_SERIAL" == emulator-5554 ]]
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
tools="$ANDROID_HOME/build-tools/36.0.0"
sdk="$ANDROID_HOME/platforms/android-35/android.jar"
dst="$PWD/target/vpn-test"
mkdir -p "$dst"/{classes,lib/x86_64}
javac -source 8 -target 8 -bootclasspath "$sdk" -d "$dst/classes" validation/vpn/VpnProbe.java bridge/DnsTls.java
"$tools/d8" --release --min-api 26 --lib "$sdk" --output "$dst" \
    "$dst"/classes/io/weave/lab/*.class "$dst"/classes/DnsTls.class
"$tools/aapt2" link --manifest validation/vpn/AndroidManifest.xml -I "$sdk" -o "$dst/base.apk"
cp target/x86_64-linux-android/release/examples/{libprobe.so,libweave_lab.so} "$dst/lib/x86_64/"
(
    cd "$dst"
    zip -q -r base.apk classes.dex lib
    "$tools/zipalign" -P 16 4 base.apk aligned.apk
    keytool -genkeypair -keystore "$RUNNER_TEMP/vpn-test.p12" -storetype PKCS12 -storepass localtest \
        -alias fixture -keyalg RSA -keysize 2048 -validity 1 -dname 'CN=Temporary test only'
    "$tools/apksigner" sign --ks "$RUNNER_TEMP/vpn-test.p12" --ks-pass pass:localtest --out probe.apk aligned.apk
)
adb install -t "$dst/probe.apk"
adb shell appops set io.weave.lab ACTIVATE_VPN allow
adb shell am start -W -n io.weave.lab/.VpnProbe
for tick in {1..60}; do
    adb logcat -d -s WeaveTunTest:I AndroidRuntime:E > "$dst/output.log"
    if grep -Eq 'TUN_DEVICE_OK|TUN_FAILED|Process: io.weave.lab' "$dst/output.log"; then break; fi
    sleep 1
done
tail -80 "$dst/output.log"
grep -q 'TUN_DEVICE_OK Android' "$dst/output.log"
adb shell am force-stop io.weave.lab
