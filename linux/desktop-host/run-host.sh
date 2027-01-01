#!/usr/bin/env bash
set -euo pipefail

if [[ "${1:-}" != inside ]]; then
  work="$(mktemp -d /tmp/weave-xfce-host.XXXXXXXX)"
  trap 'rm -rf -- "$work"' EXIT
  export WEAVE_XFCE_TEST_ROOT="$work"
  export HOME="$work/home" XDG_CONFIG_HOME="$work/config" XDG_CACHE_HOME="$work/cache" XDG_DATA_HOME="$work/data" XDG_RUNTIME_DIR="$work/runtime"
  mkdir -m 700 "$HOME" "$XDG_CONFIG_HOME" "$XDG_CACHE_HOME" "$XDG_DATA_HOME" "$XDG_RUNTIME_DIR"
  (umask 077; printf '%s\n' WEAVE_XFCE_TEST_ONLY >"$work/marker")
  dbus-run-session -- xvfb-run -a -s '-screen 0 1280x900x24' bash "$0" inside
  exit
fi
work="${WEAVE_XFCE_TEST_ROOT:?private fixture root required}"
test "$(cat "$work/marker")" = WEAVE_XFCE_TEST_ONLY
test "$XDG_CONFIG_HOME" = "$work/config"
test "$HOME" = "$work/home"
test "$(id -u)" = 10001
test "$(stat -c %a "$work")" = 700
test -n "${DBUS_SESSION_BUS_ADDRESS:-}"
test -n "${DISPLAY:-}"
panel=''
cleanup() {
  if [[ -n "$panel" ]]; then kill "$panel" 2>/dev/null || true; wait "$panel" 2>/dev/null || true; fi
}
trap cleanup EXIT
owner() {
  gdbus call --session --timeout 2 --dest org.freedesktop.DBus --object-path /org/freedesktop/DBus \
    --method org.freedesktop.DBus.NameHasOwner org.kde.StatusNotifierWatcher
}
host() {
  gdbus call --session --timeout 2 --dest org.kde.StatusNotifierWatcher --object-path /StatusNotifierWatcher \
    --method org.freedesktop.DBus.Properties.Get org.kde.StatusNotifierWatcher IsStatusNotifierHostRegistered
}
test "$(owner)" = '(false,)'
echo WEAVE_XFCE_HOST_ABSENT_OK
xfce4-panel --version
default=/etc/xdg/xfce4/panel/default.xml
test -f "$default"
grep -q 'value="systray"' "$default"
cfg="$XDG_CONFIG_HOME/xfce4/xfconf/xfce-perchannel-xml"
mkdir -p "$cfg"
cp -- "$default" "$cfg/xfce4-panel.xml"
xfce4-panel --disable-wm-check --sm-client-disable >"$work/panel.log" 2>&1 &
panel=$!
ready=0
for _ in $(seq 1 100); do
  if [[ "$(owner 2>/dev/null || true)" == '(true,)' && "$(host 2>/dev/null || true)" == '(<true>,)' ]]; then ready=1; break; fi
  if ! kill -0 "$panel" 2>/dev/null; then break; fi
  sleep 0.1
done
cat "$work/panel.log"
test "$ready" = 1
kill -0 "$panel"
gdbus introspect --session --dest org.kde.StatusNotifierWatcher --object-path /StatusNotifierWatcher | grep -E 'RegisterStatusNotifierItem|IsStatusNotifierHostRegistered'
host
# This is the installed official panel, not a mock watcher; confirm its visible X window.
mapfile -t wins < <(xdotool search --onlyvisible --class 'xfce4-panel')
test "${#wins[@]}" -ge 1
echo "WEAVE_XFCE_HOST_PRESENT_OK windows=${#wins[@]} actual-installed-panel"
xfce4-panel --quit
wait "$panel"
panel=''
gone=0
for _ in $(seq 1 100); do
  if [[ "$(owner 2>/dev/null || true)" == '(false,)' ]]; then gone=1; break; fi
  sleep 0.1
done
test "$gone" = 1
echo WEAVE_XFCE_HOST_REMOVED_OK
