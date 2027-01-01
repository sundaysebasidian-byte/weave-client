#!/usr/bin/env bash
set -euo pipefail

binary="$(realpath linux/ui/target/debug/weave-linux-desktop)"
work="$(mktemp -d)"
pid=''
cleanup() {
  if [[ -n "$pid" ]]; then kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; fi
  rm -rf -- "$work"
}
trap cleanup EXIT
export XDG_CONFIG_HOME="$work/config"
export GDK_BACKEND=x11

for mode in wide narrow; do
  WEAVE_UI_SMOKE="$mode" "$binary" >"$work/$mode.log" 2>&1 &
  pid=$!
  ready=0
  for _ in $(seq 1 100); do
    if grep -Fq 'WEAVE_UI_SMOKE_OK' "$work/$mode.log"; then ready=1; break; fi
    if ! kill -0 "$pid" 2>/dev/null; then break; fi
    sleep 0.1
  done
  cat "$work/$mode.log"
  test "$ready" = 1
  mapfile -t windows < <(xdotool search --onlyvisible --name '^Weave Linux$')
  test "${#windows[@]}" = 1
  window="${windows[0]}"
  sleep 0.4
  import -window "$window" "$work/$mode.png"
  dimensions="$(identify -format '%wx%h' "$work/$mode.png")"
  echo "WEAVE_NATIVE_SCREEN $mode $dimensions"
  if [[ "$mode" == wide ]]; then test "$dimensions" = 1120x760; else test "$dimensions" = 720x600; fi
  awk '/^(Pss|Rss):/{print}' "/proc/$pid/smaps_rollup"
  a="$(awk '{print $14+$15}' "/proc/$pid/stat")"
  sleep 2
  b="$(awk '{print $14+$15}' "/proc/$pid/stat")"
  echo "WEAVE_NATIVE_IDLE_TICKS $mode $((b-a)) over_2s"
  convert "$work/$mode.png" -strip -quality 78 "$work/$mode.jpg"
  sha256sum "$work/$mode.jpg"
  echo "WEAVE_SCREEN_${mode}_BEGIN"
  base64 -w 120 "$work/$mode.jpg"
  echo "WEAVE_SCREEN_${mode}_END"
  kill "$pid"
  wait "$pid" 2>/dev/null || true
  pid=''
done
