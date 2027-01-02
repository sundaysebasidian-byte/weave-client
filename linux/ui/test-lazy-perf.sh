#!/usr/bin/env bash
set -euo pipefail
test "${GITHUB_ACTIONS:-}" = true
test "${GITHUB_REPOSITORY:-}" = sundaysebasidian-byte/weave-client
test "$(id -u)" != 0
baseline=5306c0a6553f4b3f2e35af76201b25016511f868
git fetch --no-tags --depth 1 origin "$baseline"
test "$(git rev-parse FETCH_HEAD)" = "$baseline"
prior="$RUNNER_TEMP/weave-perf-r30"
bin="$RUNNER_TEMP/weave-paired-perf"
mkdir -m 700 "$prior" "$bin"
git archive FETCH_HEAD linux | tar -x -C "$prior"
export CARGO_TARGET_DIR="$RUNNER_TEMP/weave-perf-target"
export CARGO_PROFILE_RELEASE_STRIP=symbols
cargo build --release --locked --no-default-features --manifest-path linux/ui/Cargo.toml
install -m 755 "$CARGO_TARGET_DIR/release/weave-linux-desktop" "$bin/candidate"
cargo build --release --locked --no-default-features --manifest-path "$prior/linux/ui/Cargo.toml"
install -m 755 "$CARGO_TARGET_DIR/release/weave-linux-desktop" "$bin/baseline"
if cmp -s "$bin/baseline" "$bin/candidate"; then exit 1; fi
echo "WEAVE_LAZY_PERF_SOURCE baseline=$baseline candidate=$(git rev-parse HEAD)"
pkg-config --modversion gtk4
dbus-run-session -- xvfb-run -a -s '-screen 0 1280x900x24' /usr/bin/python3 -B linux/ui/measure-lazy-catalog.py
