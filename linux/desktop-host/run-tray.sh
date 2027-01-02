#!/usr/bin/env bash
set -euo pipefail

if [[ "${1:-}" != inside ]]; then
  work="$(mktemp -d /tmp/weave-linux-smoke.XXXXXXXX)"
  trap 'rm -rf -- "$work"' EXIT
  export WEAVE_SMOKE_ROOT="$work"
  export HOME="$work/home" XDG_CONFIG_HOME="$work/config" XDG_CACHE_HOME="$work/cache" XDG_DATA_HOME="$work/data" XDG_RUNTIME_DIR="$work/runtime"
  export GDK_BACKEND=x11 GSK_RENDERER=cairo
  mkdir -m 700 "$HOME" "$XDG_CONFIG_HOME" "$XDG_CACHE_HOME" "$XDG_DATA_HOME" "$XDG_RUNTIME_DIR"
  (umask 077; printf '%s\n' WEAVE_LINUX_SYNTHETIC_TEST_ONLY >"$work/test-only")
  dbus-run-session -- xvfb-run -a -s '-screen 0 1280x900x24' bash "$0" inside
  exit
fi
work="${WEAVE_SMOKE_ROOT:?private fixture root required}"
test "$(cat "$work/test-only")" = WEAVE_LINUX_SYNTHETIC_TEST_ONLY
test "$XDG_CONFIG_HOME" = "$work/config"
test "$HOME" = "$work/home"
test "$(id -u)" = 10001
test "$(stat -c %a "$work")" = 700
test -n "${DBUS_SESSION_BUS_ADDRESS:-}"
app=''
panel=''
cleanup() {
  for pid in "$app" "$panel"; do
    if [[ -n "$pid" ]]; then kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; fi
  done
}
trap cleanup EXIT
owner() {
  gdbus call --session --timeout 2 --dest org.freedesktop.DBus --object-path /org/freedesktop/DBus \
    --method org.freedesktop.DBus.NameHasOwner org.kde.StatusNotifierWatcher
}
prop() {
  gdbus call --session --timeout 2 --dest org.kde.StatusNotifierWatcher --object-path /StatusNotifierWatcher \
    --method org.freedesktop.DBus.Properties.Get org.kde.StatusNotifierWatcher "$1"
}
wait_marker() {
  local token="$1" count="${2:-1}" n
  for _ in $(seq 1 150); do
    n="$(grep -Fc "$token" "$work/ui.log" || true)"
    if [[ "$n" -ge "$count" ]]; then return 0; fi
    if ! kill -0 "$app" 2>/dev/null; then break; fi
    sleep 0.1
  done
  cat "$work/ui.log"
  return 1
}
visible_window() {
  xdotool search --onlyvisible --name '^Weave Linux$'
}
wait_visible() {
  local windows
  for _ in $(seq 1 100); do
    windows="$(visible_window 2>/dev/null || true)"
    if [[ -n "$windows" && "$windows" != *$'\n'* ]]; then printf '%s\n' "$windows"; return 0; fi
    sleep 0.1
  done
  return 1
}
wait_hidden() {
  for _ in $(seq 1 100); do
    if ! visible_window >/dev/null 2>&1; then return 0; fi
    sleep 0.1
  done
  return 1
}
close_app() {
  local window
  window="$(wait_visible)"
  xdotool windowfocus "$window"
  xdotool key --clearmodifiers ctrl+q
  for _ in $(seq 1 100); do
    if ! kill -0 "$app" 2>/dev/null; then wait "$app"; app=''; return 0; fi
    sleep 0.1
  done
  return 1
}
start_panel() {
  local cfg ready=0
  cfg="$XDG_CONFIG_HOME/xfce4/xfconf/xfce-perchannel-xml"
  mkdir -p "$cfg"
  cp -- /etc/xdg/xfce4/panel/default.xml "$cfg/xfce4-panel.xml"
  xfce4-panel --disable-wm-check --sm-client-disable >"$work/panel.log" 2>&1 &
  panel=$!
  for _ in $(seq 1 100); do
    if [[ "$(owner 2>/dev/null || true)" == '(true,)' && "$(prop IsStatusNotifierHostRegistered 2>/dev/null || true)" == '(<true>,)' ]]; then ready=1; break; fi
    if ! kill -0 "$panel" 2>/dev/null; then break; fi
    sleep 0.1
  done
  test "$ready" = 1 || { cat "$work/panel.log"; return 1; }
}
stop_panel() {
  xfce4-panel --quit
  wait "$panel"
  panel=''
  for _ in $(seq 1 100); do
    if [[ "$(owner 2>/dev/null || true)" == '(false,)' ]]; then return 0; fi
    sleep 0.1
  done
  return 1
}
item_name() {
  local found
  found="$(prop RegisteredStatusNotifierItems | grep -oE ':[0-9]+\.[0-9]+/StatusNotifierItem' | sort -u)"
  test -n "$found" && [[ "$found" != *$'\n'* ]]
  printf '%s\n' "${found%/StatusNotifierItem}"
}
test "$(owner)" = '(false,)'
WEAVE_UI_SMOKE=tray-no-host /fixture/weave-linux-desktop >"$work/ui.log" 2>&1 &
app=$!
wait_marker WEAVE_TRAY_NO_HOST_VISIBLE_OK
wait_visible >/dev/null
cat "$work/ui.log"
close_app
echo WEAVE_TRAY_NATIVE_NO_HOST_CLOSE_OK
start_panel
WEAVE_UI_SMOKE=tray-host /fixture/weave-linux-desktop >"$work/ui.log" 2>&1 &
app=$!
wait_marker WEAVE_TRAY_SMOKE_READY_HIDDEN
wait_hidden
item="$(item_name)"
gdbus call --session --timeout 2 --dest "$item" --object-path /StatusNotifierItem \
  --method org.freedesktop.DBus.Properties.Get org.kde.StatusNotifierItem Id | grep -F 'weave-linux-prototype'
gdbus call --session --timeout 2 --dest "$item" --object-path /StatusNotifierItem \
  --method org.freedesktop.DBus.Properties.Get org.kde.StatusNotifierItem IconPixmap >"$work/icon.txt"
grep -q '32, 32' "$work/icon.txt"
sleep 0.5
import -window root "$work/panel-with-item.png"
convert "$work/panel-with-item.png" -strip -quality 78 "$work/panel-with-item.jpg"
sha256sum "$work/panel-with-item.jpg"
echo WEAVE_TRAY_SCREEN_BEGIN
base64 -w 120 "$work/panel-with-item.jpg"
echo WEAVE_TRAY_SCREEN_END
# The actual installed watcher registered the item; invoke its real exposed
# activation method, then independently observe the native GTK window.
gdbus call --session --timeout 2 --dest "$item" --object-path /StatusNotifierItem --method org.kde.StatusNotifierItem.Activate 0 0
wait_marker WEAVE_TRAY_WINDOW_PRESENTED
window="$(wait_visible)"
echo WEAVE_TRAY_NATIVE_ACTIVATE_OK registered-host-local-method-real-window
xdotool windowfocus "$window"
xdotool key --clearmodifiers alt+h
wait_marker WEAVE_TRAY_WINDOW_HIDDEN 2
wait_hidden
# Actual stock-panel fixture screenshot previously located the fixed Weave
# icon at this position; validate the visible black/white glyph region first.
import -window root "$work/pointer-panel.png"
test "$(identify -format '%wx%h' "$work/pointer-panel.png")" = 1280x900
dark="$(convert "$work/pointer-panel.png" -crop 24x24+1078+1 +repage -colorspace Gray -threshold 12% -format '%[fx:1-mean]' info:)"
bright="$(convert "$work/pointer-panel.png" -crop 24x24+1078+1 +repage -colorspace Gray -threshold 45% -format '%[fx:mean]' info:)"
awk -v d="$dark" -v b="$bright" 'BEGIN {exit !(d>0.07 && b>0.005)}'
echo "WEAVE_TRAY_POINTER_TARGET dark=$dark bright=$bright x=1090 y=13"
xdotool mousemove 1090 13 click 1
wait_marker WEAVE_TRAY_WINDOW_PRESENTED 2
window="$(wait_visible)"
echo WEAVE_TRAY_NATIVE_POINTER_OK official-panel-click-real-window
xdotool windowfocus "$window"
xdotool key --clearmodifiers alt+h
wait_marker WEAVE_TRAY_WINDOW_HIDDEN 3
wait_hidden
stop_panel
wait_marker WEAVE_TRAY_HOST_LOST_RESTORED
window="$(wait_visible)"
echo WEAVE_TRAY_NATIVE_HOST_LOSS_OK actual-window-restored
start_panel
xdotool windowfocus "$window"
xdotool key --clearmodifiers alt+t
wait_marker WEAVE_TRAY_REGISTERED_REAL_HOST 2
item2="$(item_name)"
test "$item2" != "$item"
cat "$work/ui.log"
close_app
gone=0
for _ in $(seq 1 100); do
  if items="$(prop RegisteredStatusNotifierItems)" && [[ "$items" != *"$item2/StatusNotifierItem"* ]] && [[ "$(prop IsStatusNotifierHostRegistered)" == '(<true>,)' ]]; then gone=1; break; fi
  sleep 0.1
done
test "$gone" = 1
echo WEAVE_TRAY_NATIVE_CLOSE_OK actual-watcher-item-removed
# Normal user-session application launch is deliberately not in smoke mode.
# A second launch must activate the original process/window, not create
# another tray item, local state writer, or hidden desktop monitor.
unset WEAVE_UI_SMOKE
/fixture/weave-linux-desktop >"$work/normal.log" 2>&1 &
app=$!
window="$(wait_visible)"
test "$(xdotool getwindowpid "$window")" = "$app"
session_app=io.weave.client.linux.prototype
gdbus call --session --timeout 2 --dest org.freedesktop.DBus --object-path /org/freedesktop/DBus \
    --method org.freedesktop.DBus.NameHasOwner "$session_app" | grep -Fx '(true,)'
timeout 8 /fixture/weave-linux-desktop
test "$(wait_visible)" = "$window"
test "$(xdotool getwindowpid "$window")" = "$app"
echo WEAVE_TRAY_SINGLE_VISIBLE_OK same-window-same-process
xdotool windowfocus "$window"
xdotool key --clearmodifiers alt+t
normal_item=''
for _ in $(seq 1 100); do
  normal_item="$(item_name 2>/dev/null || true)"
  if [[ -n "$normal_item" ]]; then break; fi
  sleep 0.1
done
test -n "$normal_item"
# Repeat hidden activation twice to exercise stale-watchdog invalidation.
for i in 1 2 3; do
  xdotool windowfocus "$window"
  xdotool key --clearmodifiers alt+h
  wait_hidden
  timeout 8 /fixture/weave-linux-desktop
  test "$(wait_visible)" = "$window"
  test "$(xdotool getwindowpid "$window")" = "$app"
  test "$(item_name)" = "$normal_item"
  echo "WEAVE_TRAY_SINGLE_REOPEN_OK cycle=$i same-window-same-process-same-item"
done
sleep 4
test "$(wait_visible)" = "$window"
test "$(item_name)" = "$normal_item"
close_app
gone=0
for _ in $(seq 1 100); do
  if items="$(prop RegisteredStatusNotifierItems)" && [[ "$items" != *"$normal_item/StatusNotifierItem"* ]]; then gone=1; break; fi
  sleep 0.1
done
test "$gone" = 1
echo WEAVE_TRAY_SINGLE_CLOSE_OK actual-watcher-item-removed
# Real persistent opt-in: ordinary process starts visibly, explicit preference,
# actual close request hides only after the same real registered host/item.
policy="$XDG_CONFIG_HOME/weave-linux-prototype/tray-close-behavior"
test ! -e "$policy"
wait_item_gone() {
  local old="$1"
  for _ in $(seq 1 100); do
    if items="$(prop RegisteredStatusNotifierItems)" && [[ "$items" != *"$old/StatusNotifierItem"* ]]; then return 0; fi
    sleep .1
  done
  return 1
}
wait_item() {
  local found
  for _ in $(seq 1 100); do
    found="$(item_name 2>/dev/null || true)"
    if [[ -n "$found" ]]; then printf '%s\n' "$found"; return 0; fi
    kill -0 "$app" || return 1
    sleep .1
  done
  return 1
}
/fixture/weave-linux-desktop >"$work/normal-policy.log" 2>&1 &
app=$!
window="$(wait_visible)"
xdotool windowfocus "$window"
xdotool key --clearmodifiers alt+shift+t
policy_item="$(wait_item)"
cmp <(printf 'WEAVE_TRAY_CLOSE_V1\nhide\n') "$policy"
test "$(stat -c %a "$policy")" = 600
test "$(wait_visible)" = "$window"
xdotool key --clearmodifiers alt+F4
wait_hidden
kill -0 "$app"
test "$(item_name)" = "$policy_item"
timeout 8 /fixture/weave-linux-desktop
test "$(wait_visible)" = "$window"
test "$(xdotool getwindowpid "$window")" = "$app"
test "$(item_name)" = "$policy_item"
close_app
wait_item_gone "$policy_item"
echo WEAVE_TRAY_POLICY_NATIVE_CLOSE_QUIT actual-opt-in-normal-close-same-process-reopen-explicit-quit
# Restart with remembered opt-in: registration, not hidden startup.
 /fixture/weave-linux-desktop >"$work/normal-policy-restart.log" 2>&1 &
app=$!
window="$(wait_visible)"
policy_item="$(wait_item)"
test "$(wait_visible)" = "$window"
xdotool windowfocus "$window";xdotool key --clearmodifiers alt+F4
wait_hidden
kill -0 "$app"
stop_panel
window="$(wait_visible)"
test "$(xdotool getwindowpid "$window")" = "$app"
# No host remains: normal close must exit, not leave an invisible process.
xdotool windowfocus "$window";xdotool key --clearmodifiers alt+F4
for _ in $(seq 1 100); do if ! kill -0 "$app" 2>/dev/null; then break; fi; sleep .1; done
if kill -0 "$app" 2>/dev/null; then exit 1; fi
wait "$app";app=''
echo WEAVE_TRAY_POLICY_NATIVE_HOST_LOSS actual-visible-restart-real-host-restored-no-host-close-exits
start_panel
# Real deferred Quit with a persisted policy and a real XFCE host. The held
# catalog writer lock refuses first; exact intent must clear immediately.
WEAVE_UI_SMOKE=tray-policy-pending-quit /fixture/weave-linux-desktop >"$work/ui.log" 2>&1 &
app=$!
wait_marker WEAVE_TRAY_PENDING_QUIT_REFUSAL_CLEARED
wait_marker WEAVE_CATALOG_CLOSE_REFUSAL_OK
wait_marker WEAVE_CATALOG_PENDING_CLOSE_DEFERRED
for _ in $(seq 1 100); do if ! kill -0 "$app" 2>/dev/null; then break; fi; sleep .1; done
if kill -0 "$app" 2>/dev/null; then cat "$work/ui.log"; exit 1; fi
wait "$app";app=''
catalog="$XDG_CONFIG_HOME/weave-linux-prototype/catalog-data/catalog"
cmp <(printf 'WEAVE_LOCAL_CATALOG_V1\n1001\n1000\t关闭前保存\n') "$catalog"
cmp <(printf 'WEAVE_LOCAL_CATALOG_V1\n1000\n') "$catalog.previous"
cat "$work/ui.log"
echo WEAVE_TRAY_POLICY_NATIVE_PENDING_QUIT actual-held-lock-refusal-cleared-successful-durable-exit
stop_panel
# Remembered opt-in without any host still starts visibly. Explicit off
# persists separately, and the next actual restart with host stays unregistered.
 /fixture/weave-linux-desktop >"$work/normal-policy-no-host.log" 2>&1 &
app=$!
window="$(wait_visible)"
test "$(owner)" = '(false,)'
xdotool windowfocus "$window";xdotool key --clearmodifiers alt+shift+t
for _ in $(seq 1 100); do
  if cmp -s <(printf 'WEAVE_TRAY_CLOSE_V1\nexit\n') "$policy"; then break; fi
  sleep .1
done
cmp <(printf 'WEAVE_TRAY_CLOSE_V1\nexit\n') "$policy"
close_app
start_panel
/fixture/weave-linux-desktop >"$work/normal-policy-off.log" 2>&1 &
app=$!
window="$(wait_visible)"
sleep 1
test -z "$(item_name 2>/dev/null || true)"
test "$(wait_visible)" = "$window"
xdotool windowfocus "$window";xdotool key --clearmodifiers alt+F4
for _ in $(seq 1 100); do if ! kill -0 "$app" 2>/dev/null; then break; fi; sleep .1; done
if kill -0 "$app" 2>/dev/null; then exit 1; fi
wait "$app";app=''
echo WEAVE_TRAY_POLICY_NATIVE_OFF actual-persisted-off-visible-no-item-normal-exit
stop_panel
