#!/usr/bin/env bash
set -euo pipefail
work="$(mktemp -d /tmp/weave-linux-smoke.XXXXXXXX)"
pid=''
cleanup() {
  if [[ -n "$pid" ]]; then kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; fi
  rm -rf -- "$work"
}
trap cleanup EXIT
export HOME="$work/home"
export XDG_CACHE_HOME="$work/cache"
export XDG_CONFIG_HOME="$work/config"
export WEAVE_SMOKE_ROOT="$work"
export GDK_BACKEND=x11
export GSK_RENDERER=cairo
mkdir -m 700 "$HOME"
(umask 077; printf '%s\n' 'WEAVE_LINUX_SYNTHETIC_TEST_ONLY' >"$work/test-only")
WEAVE_UI_SMOKE=core-ui WEAVE_UI_CORE_FIXTURE=1 /fixture/weave-linux-desktop >"$work/ui.log" 2>&1 &
pid=$!
ready=0
for _ in $(seq 1 300); do
  if grep -Fq 'WEAVE_CORE_UI_READY_FOR_CAPTURE' "$work/ui.log"; then ready=1; break; fi
  if ! kill -0 "$pid" 2>/dev/null; then break; fi
  sleep 0.1
done
cat "$work/ui.log"
test "$ready" = 1
mapfile -t windows < <(xdotool search --onlyvisible --name '^Weave Linux$')
test "${#windows[@]}" = 1
window="${windows[0]}"
sleep 0.4
import -window "$window" "$work/core-ui.png"
dimensions="$(identify -format '%wx%h' "$work/core-ui.png")"
test "$dimensions" = 1120x760
echo "WEAVE_CORE_UI_NATIVE_SCREEN $dimensions"
awk '/^(Pss|Rss):/{print}' "/proc/$pid/smaps_rollup"
convert "$work/core-ui.png" -strip -quality 78 "$work/core-ui.jpg"
sha256sum "$work/core-ui.jpg"
echo WEAVE_CORE_UI_SCREEN_BEGIN
base64 -w 120 "$work/core-ui.jpg"
echo WEAVE_CORE_UI_SCREEN_END
xdotool windowfocus "$window"
xdotool key --clearmodifiers alt+s
ready=0
for _ in $(seq 1 120); do
  if grep -Fq 'WEAVE_CORE_UI_STOP_OK graceful=true' "$work/ui.log"; then ready=1; break; fi
  sleep 0.1
done
test "$ready" = 1
old_started="$(grep -c '^WEAVE_CORE_UI_EVENT Started ' "$work/ui.log")"
xdotool key --clearmodifiers alt+b
ready=0
for _ in $(seq 1 150); do
  new_started="$(grep -c '^WEAVE_CORE_UI_EVENT Started ' "$work/ui.log")"
  if [[ "$new_started" -gt "$old_started" ]]; then ready=1; break; fi
  sleep 0.1
done
test "$ready" = 1
xdotool key --clearmodifiers alt+q
ready=0
for _ in $(seq 1 150); do
  if ! kill -0 "$pid" 2>/dev/null; then ready=1; break; fi
  sleep 0.1
done
cat "$work/ui.log"
test "$ready" = 1
wait "$pid"
pid=''
grep -Fq 'WEAVE_CORE_UI_CLOSED graceful=true' "$work/ui.log"
for comm in /proc/[0-9]*/comm; do
  if grep -Fxq mihomo "$comm" 2>/dev/null; then echo "owned core survived GUI close" >&2; exit 1; fi
done
echo "WEAVE_CORE_UI_GRACEFUL_CLOSE_OK real-x11-keyboard-stop-restart-close no-owned-core-left"

# A second private native window proves that closing a submitted Start cannot
# be overwritten by that operation's later successful worker receipt. The
# existing established close lifecycle above remains unchanged.
WEAVE_UI_SMOKE=core-ui WEAVE_UI_CORE_FIXTURE=1 WEAVE_UI_CORE_PENDING_CLOSE_TEST=1 /fixture/weave-linux-desktop >"$work/pending-close.log" 2>&1 &
pid=$!
ready=0
for _ in $(seq 1 240); do
  if ! kill -0 "$pid" 2>/dev/null; then ready=1; break; fi
  sleep 0.1
done
cat "$work/pending-close.log"
test "$ready" = 1
wait "$pid"
pid=''
grep -Fq 'WEAVE_CORE_UI_PENDING_CLOSE_OWNERSHIP_OK real-gtk-close-request-during-pending-start' "$work/pending-close.log"
grep -Eq 'WEAVE_CORE_UI_COMMAND_TERMINAL ticket=[0-9]+ kind=Started' "$work/pending-close.log"
grep -Fq 'WEAVE_CORE_UI_STALE_OR_CLOSING_NOTICE_IGNORED kind=Started' "$work/pending-close.log"
grep -Fq 'WEAVE_CORE_UI_CLOSED graceful=true' "$work/pending-close.log"
if grep -Eq '^WEAVE_CORE_UI_EVENT (Started|Verified)' "$work/pending-close.log"; then
  echo 'closing window accepted a stale operation result' >&2; exit 1
fi
for comm in /proc/[0-9]*/comm; do
  if grep -Fxq mihomo "$comm" 2>/dev/null; then echo "owned core survived pending GUI close" >&2; exit 1; fi
done
echo WEAVE_CORE_UI_PENDING_CLOSE_ACTUAL_GREEN no-stale-ready-owned-child-retired
