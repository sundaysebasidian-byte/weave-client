#!/usr/bin/env bash
set -euo pipefail
image='system-images;android-35;default;x86_64'
ndk=29.0.14206865
bin="$ANDROID_HOME/ndk/$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$bin/aarch64-linux-android26-clang"
export CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER="$bin/x86_64-linux-android26-clang"
export ANDROID_SERIAL=emulator-5554
rustc -Vv
rustup target add aarch64-linux-android x86_64-linux-android
sdkmanager --install "ndk;$ndk" emulator platform-tools "build-tools;36.0.0" "platforms;android-35" "$image" > "$RUNNER_TEMP/sdk.log" || { tail -c 1500 "$RUNNER_TEMP/sdk.log"; exit 1; }
for target in aarch64-linux-android x86_64-linux-android; do
    cargo build --locked --offline --release --target "$target"
    cargo test --locked --offline --release --target "$target" --tests --no-run
    cargo build --offline --locked --release --target "$target" --example weave_lab
    triple=${target%%-*}
    out="target/$target/release/examples"
    "$bin/${triple}-linux-android26-clang" -shared -fPIC bridge/android.c -o "$out/libprobe.so" \
        -L"$out" -lweave_lab -Wl,-z,defs -Wl,-rpath,'$ORIGIN'
done
sudo setfacl -m "u:$(id -un):rw" /dev/kvm
echo no | avdmanager create avd -n weave-lab -k "$image"
"$ANDROID_HOME/emulator/emulator" @weave-lab -port 5554 -no-window -no-audio \
    -no-snapshot -no-boot-anim -no-metrics -gpu swiftshader \
    -accel on -memory 3072 > "$RUNNER_TEMP/avd.log" 2>&1 &
pid=$!
trap 'adb emu kill || true' EXIT
for i in {1..180}; do
    if ! kill -0 "$pid"; then tail -80 "$RUNNER_TEMP/avd.log"; exit 1; fi
    if [[ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]]; then break; fi
    sleep 2
done
[[ "$(adb shell getprop sys.boot_completed | tr -d '\r')" == 1 ]]
adb shell getprop ro.build.version.sdk
adb shell getprop ro.product.cpu.abi
if [[ "${1:-}" == --vpn-compare ]]; then
    cargo build --offline --locked --release --target x86_64-linux-android --example tun_device --example tun_bench
    export TEST_CC="$bin/x86_64-linux-android35-clang"
    bash validation/vpn/test.sh --compare
    exit 0
fi
if [[ "${1:-}" == --vpn ]]; then
    python3 validation/encrypted.py vpn
    exit 0
fi
if [[ "${1:-}" == --soak ]]; then
    cargo build --offline --locked --release --example compare --target x86_64-linux-android
    out=target/x86_64-linux-android/release
    guest=/data/local/tmp
    adb push "$out/weave-core" "$out/examples/compare" "$guest/"
    adb shell chmod 700 "$guest/weave-core" "$guest/compare"
    adb shell "$guest/compare" --soak "$guest/weave-core" "$guest/soak" 1800
    exit 0
fi
export CARGO_TARGET_X86_64_LINUX_ANDROID_RUNNER="bash $PWD/validation/run-android.sh"
cargo test --locked --offline --release --target x86_64-linux-android --tests -- --test-threads=1 --show-output
mkdir -p target/java
javac --release 8 -d target/java bridge/WeaveProbe.java bridge/DnsTls.java
"$ANDROID_HOME/build-tools/36.0.0/d8" --min-api 26 --output target/java \
    --lib "$ANDROID_HOME/platforms/android-35/android.jar" target/java/WeaveProbe.class target/java/io/weave/lab/DnsTls.class
out=target/x86_64-linux-android/release/examples
guest=/data/local/tmp
adb push target/java/classes.dex "$out/libweave_lab.so" "$out/libprobe.so" "$guest/"
adb shell chmod 444 "$guest/classes.dex"
adb shell "CLASSPATH=$guest/classes.dex app_process /system/bin WeaveProbe $guest/libweave_lab.so $guest/libprobe.so"
cargo build --offline --locked --release --example compare --target x86_64-linux-android
if [[ "${1:-}" == --endurance ]]; then
    adb push "$out/../weave-core" "$out/compare" "$guest/"
    adb shell chmod 700 "$guest/weave-core" "$guest/compare"
    bash validation/endurance.sh android
    exit 0
fi
python3 validation/encrypted.py android
if [[ "${WEAVE_TLS_CYCLES:-0}" == 0 ]]; then
    python3 validation/encrypted.py android-loopback
fi
cargo build --offline --locked --release --bin weave-core --target x86_64-linux-android \
    --manifest-path ../../.weave-previous/native/weave-core/Cargo.toml
python3 validation/compare.py android
