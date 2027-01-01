#!/usr/bin/env bash
set -euo pipefail
work="$(mktemp -d "${TMPDIR:-/tmp}/weave-linux-a11y.XXXXXXXX")"
pid=''
trap 'if [[ -n "$pid" ]]; then kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; fi; rm -rf -- "$work"' EXIT
mkdir -m 700 "$work/home"
export HOME="$work/home"
export XDG_CONFIG_HOME="$work/config" XDG_CACHE_HOME="$work/cache" XDG_DATA_HOME="$work/data"
export GTK_A11Y=atspi GDK_BACKEND=x11 GSK_RENDERER=cairo NO_AT_BRIDGE=0
linux/ui/target/debug/weave-linux-desktop >"$work/app.log" 2>&1 &
pid=$!
window=''
for _ in $(seq 1 150); do
  windows="$(xdotool search --onlyvisible --name '^Weave Linux$' 2>/dev/null || true)"
  if [[ -n "$windows" && "$windows" != *$'\n'* ]]; then window="$windows"; break; fi
  if ! kill -0 "$pid" 2>/dev/null; then break; fi
  sleep 0.1
done
test -n "$window"
set +e
/usr/bin/python3 linux/ui/test-a11y.py "$window" "$work"
result=$?
set -e
cat "$work/app.log"
test "$result" = 0
xdotool windowfocus "$window"
xdotool key --clearmodifiers ctrl+q
for _ in $(seq 1 100); do
  if ! kill -0 "$pid" 2>/dev/null; then wait "$pid"; pid=''; break; fi
  sleep 0.1
done
test -z "$pid"
echo WEAVE_ATSPI_NATIVE_CLOSE_OK
