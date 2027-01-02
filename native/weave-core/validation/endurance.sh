#!/usr/bin/env bash
# Run two separate instances to measure the standalone process and exercise
# real platform TLS callbacks under load on the same host.
set -euo pipefail
duration="$WEAVE_TLS_CYCLES"
if [[ "$1" == android ]]; then
    guest=/data/local/tmp
    mixed=(adb shell "$guest/compare" --soak "$guest/weave-core" "$guest/soak" "$duration")
    encrypted=(python3 validation/encrypted.py android)
else
    cargo build --offline --locked --release --example compare --bin weave-core --example weave_lab
    mixed=(target/release/examples/compare --soak target/release/weave-core "target/soak-$$" "$duration")
    encrypted=(python3 validation/encrypted.py)
    case "$RUNNER_OS" in
        Windows) encrypted=(python validation/encrypted.py) ;;
        macOS)
            ulimit -n 4096
            cp bridge/Probe.swift target/main.swift
            swiftc -import-objc-header bridge/weave_lab.h target/main.swift bridge/DnsTls.swift \
                -L target/release/examples -lweave_lab -o target/probe
            export DYLD_LIBRARY_PATH="$PWD/target/release/examples"
            ;;
    esac
fi
echo "ENDURANCE_START platform=$1 seconds=$duration revision=$(git rev-parse HEAD)"
"${encrypted[@]}" &
tls=$!
result=0
"${mixed[@]}" || result=1
wait "$tls" || result=1
if [[ "$result" != 0 ]]; then exit 1; fi
echo "ENDURANCE_OK platform=$1 seconds=$duration"
