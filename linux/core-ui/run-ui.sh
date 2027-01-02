#!/usr/bin/env bash
set -euo pipefail
mode="${1:-extracted}"
test "$#" -le 1
case "$mode" in
  extracted) ui=(env -u WEAVE_UI_INSTALLED_FIXTURE WEAVE_UI_SMOKE=core-ui WEAVE_UI_CORE_FIXTURE=1 /fixture/weave-linux-desktop);;
  installed)
    test "$(id -u)" = 10001
    test "$(ls -1 /sys/class/net)" = lo
    test ! -e /fixture/mihomo
    test -x /usr/libexec/weave-linux-prototype/core/mihomo
    ui=(env -u WEAVE_UI_CORE_FIXTURE WEAVE_UI_SMOKE=core-ui-installed WEAVE_UI_INSTALLED_FIXTURE=1 /fixture/weave-linux-installed-ui)
    ;;
  *) exit 1;;
esac
work="$(mktemp -d /tmp/weave-linux-smoke.XXXXXXXX)"
pid=''
cleanup() {
  if [[ -n "$pid" ]]; then kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; fi
  rm -rf -- "$work"
}
trap cleanup EXIT
trap 'failure=$?; echo "WEAVE_CORE_UI_FAILURE_STAGE ${stage:-startup} exit=$failure" >&2; for log in "$work/ui.log" "$work/pending-close.log"; do if [[ -f "$log" ]]; then cat "$log"; fi; done; exit "$failure"' ERR
stage=initial
export HOME="$work/home"
export XDG_CACHE_HOME="$work/cache"
export XDG_CONFIG_HOME="$work/config"
export WEAVE_SMOKE_ROOT="$work"
export GDK_BACKEND=x11
export GSK_RENDERER=cairo
mkdir -m 700 "$HOME"
(umask 077; printf '%s\n' 'WEAVE_LINUX_SYNTHETIC_TEST_ONLY' >"$work/test-only")
"${ui[@]}" >"$work/ui.log" 2>&1 &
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
# The real X11 keyboard path presents a verified owned child, demotes its
# actual response to unconfirmed, then performs a normal recheck without Start.
old_started="$(grep -c '^WEAVE_CORE_UI_EVENT Started ' "$work/ui.log")"
old_unconfirmed="$(grep -c '^WEAVE_CORE_UI_EVENT Unconfirmed ' "$work/ui.log")"
xdotool key --clearmodifiers alt+f
ready=0
for _ in $(seq 1 120); do
  new_unconfirmed="$(grep -c '^WEAVE_CORE_UI_EVENT Unconfirmed ' "$work/ui.log")"
  if [[ "$new_unconfirmed" -gt "$old_unconfirmed" ]]; then ready=1; break; fi
  sleep 0.1
done
test "$ready" = 1
grep -Fq 'WEAVE_CORE_UI_RESPONSE_UNCONFIRMED actual-http503 same-owned-child recheck-enabled direct-start-disabled' "$work/ui.log"
sleep 0.2
import -window "$window" "$work/unconfirmed.png"
test "$(identify -format '%wx%h' "$work/unconfirmed.png")" = 1120x760
convert "$work/unconfirmed.png" -strip -quality 78 "$work/unconfirmed.jpg"
sha256sum "$work/unconfirmed.jpg"
echo WEAVE_CORE_UI_UNCONFIRMED_SCREEN_BEGIN
base64 -w 120 "$work/unconfirmed.jpg"
echo WEAVE_CORE_UI_UNCONFIRMED_SCREEN_END
old_verified="$(grep -c '^WEAVE_CORE_UI_EVENT Verified ' "$work/ui.log")"
xdotool key --clearmodifiers alt+v
ready=0
for _ in $(seq 1 120); do
  new_verified="$(grep -c '^WEAVE_CORE_UI_EVENT Verified ' "$work/ui.log")"
  if [[ "$new_verified" -gt "$old_verified" ]]; then ready=1; break; fi
  sleep 0.1
done
test "$ready" = 1
test "$(grep -c '^WEAVE_CORE_UI_EVENT Started ' "$work/ui.log")" = "$old_started"
echo "WEAVE_CORE_UI_RESPONSE_RECOVERY_NATIVE_GREEN real-x11-keyboard actual-http503 normal-recheck no-restart"
# A live distinct inert listener is not a valid verification target even
# while the actual owned core remains alive. Fail before any local probe.
stage=unowned-verify
old_started="$(grep -c '^WEAVE_CORE_UI_EVENT Started ' "$work/ui.log")"
old_verified="$(grep -c '^WEAVE_CORE_UI_EVENT Verified ' "$work/ui.log")"
xdotool windowfocus "$window"
xdotool key --clearmodifiers alt+n
ready=0
for _ in $(seq 1 120); do
  if grep -Fq 'WEAVE_CORE_UI_VERIFY_UNOWNED_UNCONFIRMED no-probe same-owned-child recheck-enabled' "$work/ui.log"; then ready=1; break; fi
  if ! kill -0 "$pid" 2>/dev/null; then break; fi
  sleep .1
done
test "$ready" = 1
grep -Fq 'WEAVE_CORE_UI_LIFECYCLE_KEY ownership sensitive=true' "$work/ui.log"
grep -Fq 'WEAVE_RUST_CORE_VERIFY_OWNER_REFUSED before-probe no-local-request' "$work/ui.log"
grep -Fq 'WEAVE_RUST_CORE_VERIFY_UNOWNED_OK actual-inert-listener-no-probe same-owned-child unconfirmed' "$work/ui.log"
test "$(grep -c '^WEAVE_CORE_UI_EVENT Started ' "$work/ui.log")" = "$old_started"
test "$(grep -c '^WEAVE_CORE_UI_EVENT Verified ' "$work/ui.log")" = "$old_verified"
stage=owned-recheck
old_owner="$(grep -c '^WEAVE_RUST_CORE_VERIFY_OWNER_CONTINUITY_OK ' "$work/ui.log")"
xdotool key --clearmodifiers alt+v
ready=0
for _ in $(seq 1 120); do
  if [[ "$(grep -c '^WEAVE_CORE_UI_EVENT Verified ' "$work/ui.log")" -gt "$old_verified" ]]; then ready=1; break; fi
  sleep .1
done
test "$ready" = 1
test "$(grep -c '^WEAVE_CORE_UI_EVENT Started ' "$work/ui.log")" = "$old_started"
test "$(grep -c '^WEAVE_RUST_CORE_VERIFY_OWNER_CONTINUITY_OK ' "$work/ui.log")" -eq "$((old_owner+1))"
echo WEAVE_CORE_UI_VERIFY_UNOWNED_RECOVERY_NATIVE_GREEN no-probe same-owned-child reverified
# Actual selected-profile transition after the initial A session. The worker
# validates B before retirement; the UI has no active child after selection.
old_selected="$(grep -c '^WEAVE_CORE_UI_EVENT Selected ' "$work/ui.log" || true)"
xdotool key --clearmodifiers alt+k
ready=0
for _ in $(seq 1 150); do
  new_selected="$(grep -c '^WEAVE_CORE_UI_EVENT Selected ' "$work/ui.log" || true)"
  if [[ "$new_selected" -gt "$old_selected" ]]; then ready=1; break; fi
  sleep 0.1
done
test "$ready" = 1
grep -Fq 'WEAVE_CORE_UI_PROFILE_SELECTED Some(ProfileId(2)) validated idle no-active-child' "$work/ui.log"
test "$(grep -c '^WEAVE_CORE_UI_EVENT Started ' "$work/ui.log")" = "$old_started"
xdotool key --clearmodifiers alt+b
ready=0
for _ in $(seq 1 150); do
  new_started="$(grep -c '^WEAVE_CORE_UI_EVENT Started ' "$work/ui.log")"
  if [[ "$new_started" -gt "$old_started" ]]; then ready=1; break; fi
  sleep 0.1
done
test "$ready" = 1
xdotool key --clearmodifiers alt+v
ready=0
for _ in $(seq 1 150); do
  if grep -Fq 'WEAVE_CORE_UI_PROFILE_VERIFIED Some(ProfileId(2)) actual-selected-owned-child' "$work/ui.log"; then ready=1; break; fi
  sleep 0.1
done
test "$ready" = 1
sleep 0.2
import -window "$window" "$work/profile-b.png"
test "$(identify -format '%wx%h' "$work/profile-b.png")" = 1120x760
convert "$work/profile-b.png" -strip -quality 78 "$work/profile-b.jpg"
sha256sum "$work/profile-b.jpg"
echo WEAVE_CORE_UI_PROFILE_B_SCREEN_BEGIN
base64 -w 120 "$work/profile-b.jpg"
echo WEAVE_CORE_UI_PROFILE_B_SCREEN_END
echo "WEAVE_CORE_UI_PROFILE_SWITCH_NATIVE_GREEN actual-x11 fixed-B-selected-old-retired-explicit-start-verified"
# Same selected local session restart: actual old attempt retires before
# fresh ready, verification must be a distinct user action.
stage=same-selected-restart
old_verified="$(grep -c '^WEAVE_CORE_UI_PROFILE_VERIFIED ' "$work/ui.log")"
old_restarted="$(grep -c '^WEAVE_CORE_UI_SAME_RESTART_READY ' "$work/ui.log" || true)"
xdotool windowfocus "$window"
xdotool key --clearmodifiers ctrl+shift+r
ready=0
for _ in $(seq 1 150);do
  if [[ "$(grep -c '^WEAVE_CORE_UI_SAME_RESTART_READY ' "$work/ui.log" || true)" -gt "$old_restarted" ]];then ready=1;break;fi
  if ! kill -0 "$pid" 2>/dev/null;then break;fi
  sleep .1
done
test "$ready" = 1
grep -Fq 'WEAVE_RUST_CORE_SAME_RESTART_RETIRED ' "$work/ui.log"
grep -Fq 'WEAVE_RUST_CORE_SAME_RESTART_READY ' "$work/ui.log"
grep -Fq 'WEAVE_CORE_UI_SAME_RESTART_READY new-attempt unverified explicit-recheck' "$work/ui.log"
test "$(grep -c '^WEAVE_CORE_UI_PROFILE_VERIFIED ' "$work/ui.log")" = "$old_verified"
xdotool key --clearmodifiers alt+v
ready=0
for _ in $(seq 1 150);do
  if [[ "$(grep -c '^WEAVE_CORE_UI_PROFILE_VERIFIED ' "$work/ui.log")" -gt "$old_verified" ]];then ready=1;break;fi
  sleep .1
done
test "$ready" = 1
echo WEAVE_CORE_UI_SAME_RESTART_NATIVE_GREEN actual-keyboard old-retired new-attempt explicit-verify
# Cancel a deliberately held second same-selected restart, after the old
# attempt retired and a real new child/listener exists but has not published.
stage=same-selected-restart-cancel
held_before="$(grep -c '^WEAVE_RUST_CORE_START_HELD ' "$work/ui.log" || true)"
old_verified="$(grep -c '^WEAVE_CORE_UI_PROFILE_VERIFIED ' "$work/ui.log")"
old_restarted="$(grep -c '^WEAVE_CORE_UI_EVENT Restarted ' "$work/ui.log" || true)"
xdotool key --clearmodifiers ctrl+shift+h
ready=0
for _ in $(seq 1 150);do
  if [[ "$(grep -c '^WEAVE_RUST_CORE_START_HELD ' "$work/ui.log" || true)" -gt "$held_before" ]];then ready=1;break;fi
  sleep .1
done
test "$ready" = 1
xdotool key --clearmodifiers alt+c
ready=0
for _ in $(seq 1 100);do
  if grep -Fq 'WEAVE_CORE_UI_SAME_RESTART_CANCELLED_AFTER idle no-ready-published restart-enabled' "$work/ui.log";then ready=1;break;fi
  sleep .1
done
test "$ready" = 1
grep -Fq 'WEAVE_RUST_CORE_SAME_RESTART_CANCELLED old-retired new-owned-child-absent' "$work/ui.log"
test "$(grep -c '^WEAVE_CORE_UI_EVENT Restarted ' "$work/ui.log" || true)" = "$old_restarted"
test "$(grep -c '^WEAVE_CORE_UI_PROFILE_VERIFIED ' "$work/ui.log")" = "$old_verified"
echo WEAVE_CORE_UI_SAME_RESTART_CANCEL_NATIVE_GREEN actual-old-retirement held-new-cancel idle no-owned-child
# Re-establish the selected B normally for the preexisting stop/start tests.
old_started="$(grep -c '^WEAVE_CORE_UI_START_DISPLAY_READY ' "$work/ui.log")"
xdotool key --clearmodifiers alt+b
ready=0
for _ in $(seq 1 150);do
  if [[ "$(grep -c '^WEAVE_CORE_UI_START_DISPLAY_READY ' "$work/ui.log")" -gt "$old_started" ]];then ready=1;break;fi
  sleep .1
done
test "$ready" = 1
xdotool key --clearmodifiers alt+v
ready=0
for _ in $(seq 1 150);do
  if [[ "$(grep -c '^WEAVE_CORE_UI_PROFILE_VERIFIED ' "$work/ui.log")" -gt "$old_verified" ]];then ready=1;break;fi
  sleep .1
done
test "$ready" = 1
echo WEAVE_CORE_UI_SAME_RESTART_CANCEL_RECOVER_GREEN actual-selected-start-explicit-verify
stage=stop-before-held
xdotool windowfocus "$window"
xdotool key --clearmodifiers alt+s
ready=0
for _ in $(seq 1 120); do
  if grep -Fq 'WEAVE_CORE_UI_STOP_OK graceful=true' "$work/ui.log"; then ready=1; break; fi
  sleep 0.1
done
test "$ready" = 1
grep -Fq 'WEAVE_CORE_UI_LIFECYCLE_KEY stop sensitive=true' "$work/ui.log"
old_started="$(grep -c '^WEAVE_CORE_UI_EVENT Started ' "$work/ui.log")"
stage=held-start
held_before="$(grep -c '^WEAVE_RUST_CORE_START_HELD ' "$work/ui.log" || true)"
# Actual held readiness: fixed owned child and local listener exist, but
# generation has not published ready. Native cancellation must reap it.
xdotool windowfocus "$window"
xdotool key --clearmodifiers alt+h
ready=0
for _ in $(seq 1 70); do
  if [[ "$(grep -c '^WEAVE_RUST_CORE_START_HELD ' "$work/ui.log" || true)" -gt "$held_before" ]]; then ready=1; break; fi
  if ! kill -0 "$pid" 2>/dev/null; then break; fi
  sleep 0.1
done
test "$ready" = 1
grep -Fq 'WEAVE_CORE_UI_LIFECYCLE_KEY held sensitive=true' "$work/ui.log"
test "$(grep -c '^WEAVE_CORE_UI_EVENT Started ' "$work/ui.log")" = "$old_started"
stage=cancel-held-start
xdotool windowfocus "$window"
xdotool key --clearmodifiers alt+c
ready=0
for _ in $(seq 1 80); do
  if grep -Fq 'WEAVE_CORE_UI_START_CANCELLED no-ready-published idle restart-enabled' "$work/ui.log"; then ready=1; break; fi
  if ! kill -0 "$pid" 2>/dev/null; then break; fi
  sleep 0.1
done
test "$ready" = 1
grep -Fq 'WEAVE_CORE_UI_LIFECYCLE_KEY cancel sensitive=true' "$work/ui.log"
grep -Fq 'WEAVE_CORE_UI_CANCEL_REQUEST_ACCEPTED' "$work/ui.log"
grep -Fq 'WEAVE_RUST_CORE_START_CANCEL_OK owned-runtime-cleaned=true no-ready-published' "$work/ui.log"
test "$(grep -c '^WEAVE_CORE_UI_EVENT Started ' "$work/ui.log")" = "$old_started"
for comm in /proc/[0-9]*/comm; do
  if grep -Fxq mihomo "$comm" 2>/dev/null; then echo "owned core survived startup cancellation" >&2; exit 1; fi
done
echo WEAVE_CORE_UI_START_CANCEL_NATIVE_GREEN actual-held-child-reaped no-stale-ready idle
stage=restart-after-cancel
old_verified="$(grep -c '^WEAVE_CORE_UI_EVENT Verified ' "$work/ui.log")"
xdotool key --clearmodifiers alt+b
ready=0
for _ in $(seq 1 150); do
  new_started="$(grep -c '^WEAVE_CORE_UI_EVENT Started ' "$work/ui.log")"
  if [[ "$new_started" -gt "$old_started" ]]; then ready=1; break; fi
  sleep 0.1
done
test "$ready" = 1
xdotool key --clearmodifiers alt+v
ready=0
for _ in $(seq 1 150); do
  new_verified="$(grep -c '^WEAVE_CORE_UI_EVENT Verified ' "$work/ui.log")"
  if [[ "$new_verified" -gt "$old_verified" ]]; then ready=1; break; fi
  sleep 0.1
done
test "$ready" = 1
echo WEAVE_CORE_UI_START_CANCEL_RESTART_GREEN actual-normal-start-reverified
# Actual collision is distinct from prior cancellation and normal restart.
stage=stop-before-collision
old_stopped="$(grep -c '^WEAVE_CORE_UI_STOP_OK ' "$work/ui.log")"
xdotool key --clearmodifiers alt+s
ready=0
for _ in $(seq 1 100); do
  if [[ "$(grep -c '^WEAVE_CORE_UI_STOP_OK ' "$work/ui.log")" -gt "$old_stopped" ]]; then ready=1; break; fi
  sleep .1
done
test "$ready" = 1
old_started="$(grep -c '^WEAVE_CORE_UI_EVENT Started ' "$work/ui.log")"
old_verified="$(grep -c '^WEAVE_CORE_UI_EVENT Verified ' "$work/ui.log")"
stage=port-collision
xdotool windowfocus "$window"
xdotool key --clearmodifiers alt+i
ready=0
for _ in $(seq 1 100); do
  if grep -Fq 'WEAVE_CORE_UI_PORT_COLLISION_REFUSED no-ready no-owned-child restart-enabled' "$work/ui.log"; then ready=1; break; fi
  sleep .1
done
test "$ready" = 1
grep -Fq 'WEAVE_CORE_UI_LIFECYCLE_KEY collision sensitive=true' "$work/ui.log"
grep -Fq 'WEAVE_RUST_CORE_PORT_COLLISION_OK refused-before-validation-spawn inert-listener-accepted retired' "$work/ui.log"
test "$(grep -c '^WEAVE_CORE_UI_EVENT Started ' "$work/ui.log")" = "$old_started"
test "$(grep -c '^WEAVE_CORE_UI_EVENT Verified ' "$work/ui.log")" = "$old_verified"
for comm in /proc/[0-9]*/comm; do
  if grep -Fxq mihomo "$comm" 2>/dev/null; then echo "owned core survived refused occupied port" >&2; exit 1; fi
done
stage=restart-after-collision
old_owner="$(grep -c '^WEAVE_RUST_CORE_READY_OWNER_OK ' "$work/ui.log")"
xdotool key --clearmodifiers alt+b
ready=0
for _ in $(seq 1 150); do
  if [[ "$(grep -c '^WEAVE_CORE_UI_EVENT Started ' "$work/ui.log")" -gt "$old_started" ]]; then ready=1; break; fi
  sleep .1
done
test "$ready" = 1
test "$(grep -c '^WEAVE_RUST_CORE_READY_OWNER_OK ' "$work/ui.log")" -eq "$((old_owner+1))"
xdotool key --clearmodifiers alt+v
ready=0
for _ in $(seq 1 150); do
  if [[ "$(grep -c '^WEAVE_CORE_UI_EVENT Verified ' "$work/ui.log")" -gt "$old_verified" ]]; then ready=1; break; fi
  sleep .1
done
test "$ready" = 1
echo WEAVE_CORE_UI_PORT_COLLISION_RESTART_GREEN actual-listener-preserved-refusal-owned-readiness-reverified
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
stage=pending-close

# A second private native window proves that closing a submitted Start cannot
# be overwritten by that operation's terminal cancellation receipt. The
# existing established active-child close lifecycle above remains unchanged.
WEAVE_UI_CORE_PENDING_CLOSE_TEST=1 "${ui[@]}" >"$work/pending-close.log" 2>&1 &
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
grep -Fq 'WEAVE_CORE_UI_CLOSE_CANCEL_ACCEPTED' "$work/pending-close.log"
grep -Eq 'WEAVE_CORE_UI_COMMAND_TERMINAL ticket=[0-9]+ kind=Cancelled' "$work/pending-close.log"
grep -Fq 'WEAVE_CORE_UI_STALE_OR_CLOSING_NOTICE_IGNORED kind=Cancelled' "$work/pending-close.log"
grep -Fq 'WEAVE_CORE_UI_CLOSED graceful=true' "$work/pending-close.log"
if grep -Eq '^WEAVE_CORE_UI_EVENT (Started|Verified)' "$work/pending-close.log"; then
  echo 'closing window accepted a stale operation result' >&2; exit 1
fi
for comm in /proc/[0-9]*/comm; do
  if grep -Fxq mihomo "$comm" 2>/dev/null; then echo "owned core survived pending GUI close" >&2; exit 1; fi
done
echo WEAVE_CORE_UI_PENDING_CLOSE_ACTUAL_GREEN no-stale-ready-owned-child-retired
if [[ "$mode" == installed ]]; then
  for log in "$work/ui.log" "$work/pending-close.log"; do
    grep -Fxq "WEAVE_CORE_UI_INSTALLED_SOURCE_OK actual-installed-descriptor exact-saved-two-profiles" "$log"
    grep -Fxq "WEAVE_CORE_UI_INSTALLED_CLEANUP_OK exact-saved-profiles unchanged both-ports-free no-active-child" "$log"
  done
  echo WEAVE_CORE_UI_INSTALLED_NATIVE_GREEN exact-installed-descriptor saved-profile-switch real-keyboard cancel-restart-close both-ports-free
fi
