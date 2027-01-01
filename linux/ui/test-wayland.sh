#!/usr/bin/env bash
set -euo pipefail
work="$(mktemp -d "${TMPDIR:-/tmp}/weave-linux-smoke.XXXXXXXX")"
app_pid=''
weston_pid=''
cleanup() {
  for pid in "$app_pid" "$weston_pid"; do
    if [[ -n "$pid" ]]; then kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; fi
  done
  rm -rf -- "$work"
}
trap cleanup EXIT
export XDG_RUNTIME_DIR="$work/runtime"
export XDG_CONFIG_HOME="$work/config"
export WEAVE_SMOKE_ROOT="$work"
export WAYLAND_DISPLAY=weave-native-test
export GDK_BACKEND=wayland
export GSK_RENDERER=cairo
mkdir -m 700 "$XDG_RUNTIME_DIR"
(umask 077; printf '%s\n' 'WEAVE_LINUX_SYNTHETIC_TEST_ONLY' >"$work/test-only")
weston --backend=headless-backend.so --socket="$WAYLAND_DISPLAY" --width=1280 --height=900 --idle-time=0 --log="$work/weston.log" &
weston_pid=$!
ready=0
for _ in $(seq 1 100); do
  if [[ -S "$XDG_RUNTIME_DIR/$WAYLAND_DISPLAY" ]]; then ready=1; break; fi
  if ! kill -0 "$weston_pid" 2>/dev/null; then break; fi
  sleep 0.1
done
cat "$work/weston.log" || true
test "$ready" = 1
WEAVE_UI_SMOKE=diagnostics-wayland linux/ui/target/debug/weave-linux-desktop >"$work/app.log" 2>&1 &
app_pid=$!
ready=0
for _ in $(seq 1 150); do
  if grep -Fq 'WEAVE_UI_SMOKE_OK' "$work/app.log"; then ready=1; break; fi
  if ! kill -0 "$app_pid" 2>/dev/null; then break; fi
  sleep 0.1
done
cat "$work/app.log"
test "$ready" = 1
grep -Fq "WEAVE_DIAGNOSTIC_REPORT_OK display=Wayland" "$work/app.log"
test -S "$XDG_RUNTIME_DIR/$WAYLAND_DISPLAY"
kill -0 "$app_pid"
echo "WEAVE_WAYLAND_NATIVE_OK headless-Weston GTK-user-journey forced-Wayland"
