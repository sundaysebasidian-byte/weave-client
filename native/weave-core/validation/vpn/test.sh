#!/usr/bin/env bash
# Test-only package signed with a temporary key and installed only on this AVD.
set -euo pipefail
[[ "$GITHUB_ACTIONS" == true && "$ANDROID_SERIAL" == emulator-5554 ]]
[[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
tools="$ANDROID_HOME/build-tools/36.0.0"
sdk="$ANDROID_HOME/platforms/android-35/android.jar"
dst="$PWD/target/vpn-test"
mkdir -p "$dst"/{classes,lib/x86_64}
javac --release 8 -classpath "$sdk" -d "$dst/classes" validation/vpn/VpnProbe.java validation/vpn/LocalDns.java bridge/DnsTls.java
"$tools/d8" --release --min-api 26 --lib "$sdk" --output "$dst" \
    "$dst"/classes/io/weave/lab/*.class
"$tools/aapt2" link --manifest validation/vpn/AndroidManifest.xml -I "$sdk" -o "$dst/base.apk"
cp target/x86_64-linux-android/release/examples/{libprobe.so,libweave_lab.so} "$dst/lib/x86_64/"
duration=${WEAVE_DEVICE_SECONDS:-0}
timeout=$((60 + duration))
if [[ "${1:-}" == --compare ]]; then
    timeout=420
    python3 validation/tun_compare.py --android-prepare
    # The standalone Android release wants the system package database. Build
    # the same pinned upstream with Weave's VpnService tags and no app patches.
    property() { awk -F= -v key="$1" '$1 == key {print $2}' ../../core-lock.properties; }
    commit=$(property mihomo.commit)
    tags=$(property build.tags)
    export GOTOOLCHAIN="go$(property go.version)"
    echo "TUN_REFERENCE commit=$commit tags=$tags toolchain=$GOTOOLCHAIN"
    archive="$RUNNER_TEMP/mihomo.tar.gz"
    curl -fsSL "https://codeload.github.com/MetaCubeX/mihomo/tar.gz/$commit" -o "$archive"
    echo "$(property mihomo.commit.archive.sha256)  $archive" | sha256sum -c -
    mkdir "$RUNNER_TEMP/ref"
    tar xzf "$archive" --strip-components=1 -C "$RUNNER_TEMP/ref"
    (
        cd "$RUNNER_TEMP/ref"
        CC="$TEST_CC" GOOS=android GOARCH=amd64 CGO_ENABLED=1 go build -trimpath -mod=readonly \
            -tags "$tags" -ldflags "-s -w" -o "$dst/lib/x86_64/libmihomoref.so" .
    )
    "$TEST_CC" -shared -fPIC -Wall -Werror -Wl,-z,defs validation/vpn/driver.c -o "$dst/lib/x86_64/libdriver.so"
    for binary in tun_bench tun_device; do
        cp "target/x86_64-linux-android/release/examples/$binary" "$dst/lib/x86_64/lib$binary.so"
    done
else
    mkdir -p "$dst/assets"
    printf '%s\n%s\n%s\n' "$1" "$duration" "${WEAVE_VPN_MTU:-9000}" > "$dst/assets/tls-port"
    cp "$2" "$dst/assets/lab.der"
    if ((duration == 0)); then
        # Only this disposable test APK receives the one-run server identity.
        issuer=$(dirname "$2")
        openssl x509 -in "$issuer/lab.pem" -outform DER -out "$dst/assets/peer.der"
        openssl pkcs8 -topk8 -nocrypt -in "$issuer/leaf.key" -outform DER -out "$dst/assets/peer.pk8"
    fi
fi
(
    cd "$dst"
    if [[ -d assets ]]; then zip -q -r base.apk assets; fi
    zip -q -r base.apk classes.dex lib
    "$tools/zipalign" -P 16 4 base.apk aligned.apk
    keytool -genkeypair -keystore "$RUNNER_TEMP/vpn-test.p12" -storetype PKCS12 -storepass localtest \
        -alias fixture -keyalg RSA -keysize 2048 -validity 1 -dname 'CN=Temporary test only'
    "$tools/apksigner" sign --ks "$RUNNER_TEMP/vpn-test.p12" --ks-pass pass:localtest --out probe.apk aligned.apk
)
adb install --no-incremental -t "$dst/probe.apk"
# A fresh API 35 AVD can finish installing the APK before the package
# callbacks run. One observed case still had no operation after five reads.
for attempt in 1 2; do
    adb shell pm wait-for-handler --timeout 10000
    adb shell pm wait-for-background-handler --timeout 10000
    adb shell appops set io.weave.lab ACTIVATE_VPN allow
    adb shell appops get io.weave.lab ACTIVATE_VPN | tee "$dst/vpn-approval.log"
    grep -q '^No operations' "$dst/vpn-approval.log" || break
    if ((attempt == 1)); then sleep 1; fi
done
grep -q 'ACTIVATE_VPN: allow' "$dst/vpn-approval.log" || {
    echo "AVD did not confirm ACTIVATE_VPN for the test package" >&2
    exit 1
}
adb logcat -s WeaveTunTest:I AndroidRuntime:E System.out:I > "$dst/output.log" &
logger=$!
trap 'if kill -0 "$logger" 2>/dev/null; then kill "$logger"; fi' EXIT
adb shell am start -W -n io.weave.lab/.VpnProbe
deadline=$((SECONDS + timeout))
while ((SECONDS < deadline)); do
    if grep -Eq 'TUN_DEVICE_OK|TUN_FAILED|Process: io.weave.lab' "$dst/output.log"; then break; fi
    if ((duration > 60)); then sleep 10; else sleep 1; fi
done
grep -E 'WeaveTunTest|AndroidRuntime|TUN_HANDSHAKE' "$dst/output.log"
grep -q 'TUN_DEVICE_OK Android' "$dst/output.log"
adb shell am force-stop io.weave.lab
