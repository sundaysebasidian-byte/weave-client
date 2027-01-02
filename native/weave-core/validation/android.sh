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
sdkmanager --install "ndk;$ndk" emulator platform-tools "$image" > "$RUNNER_TEMP/sdk.log" || { tail -c 1500 "$RUNNER_TEMP/sdk.log"; exit 1; }
for target in aarch64-linux-android x86_64-linux-android; do
    cargo build --locked --offline --release --target "$target"
    cargo test --locked --offline --release --target "$target" --tests --no-run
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
export CARGO_TARGET_X86_64_LINUX_ANDROID_RUNNER="bash $PWD/validation/run-android.sh"
cargo test --locked --offline --release --target x86_64-linux-android --tests -- --test-threads=1
cargo build --offline --locked --release --example compare --target x86_64-linux-android
python3 validation/compare.py android
