#!/usr/bin/env bash
set -euo pipefail
binary="$(realpath linux/ui/target/debug/weave-linux-desktop)"
root=''
pid=''
cleanup() {
  if [[ -n "$pid" ]]; then kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; fi
  if [[ -n "$root" ]]; then rm -rf -- "$root"; fi
}
trap cleanup EXIT
export GDK_BACKEND=x11
for scenario in normal normal-cairo app-reduced system-reduced; do
  root="$(mktemp -d "${TMPDIR:-/tmp}/weave-linux-smoke.XXXXXXXX")"
  export WEAVE_SMOKE_ROOT="$root"
  export XDG_CONFIG_HOME="$root/config"
  (umask 077; printf '%s\n' WEAVE_LINUX_SYNTHETIC_TEST_ONLY >"$root/test-only")
  renderer=()
  mode="motion-$scenario"
  if [[ "$scenario" == normal-cairo ]]; then renderer=(GSK_RENDERER=cairo); mode=motion-normal; fi
  env -u GSK_RENDERER "${renderer[@]}" WEAVE_UI_SMOKE="$mode" "$binary" >"$root/ui.log" 2>&1 &
  pid=$!
  ready=0
  for _ in $(seq 1 100); do
    if grep -Fq WEAVE_NATIVE_MOTION_OK "$root/ui.log"; then ready=1; break; fi
    if ! kill -0 "$pid" 2>/dev/null; then break; fi
    sleep 0.1
  done
  cat "$root/ui.log"
  test "$ready" = 1
  if [[ "$scenario" == normal || "$scenario" == normal-cairo ]]; then
    grep -Fq 'mode=normal' "$root/ui.log"
    grep -Fq 'callback-removed' "$root/ui.log"
  else
    grep -Fq 'intermediate=0 ticks=0 final-state-drawn' "$root/ui.log"
  fi
  mapfile -t windows < <(xdotool search --onlyvisible --name '^Weave Linux$')
  test "${#windows[@]}" = 1
  window="${windows[0]}"
  import -window "$window" "$root/motion.png"
  dimensions="$(identify -format '%wx%h' "$root/motion.png")"
  test "$dimensions" = 1120x760
  convert "$root/motion.png" -strip -quality 78 "$root/motion.jpg"
  echo "WEAVE_MOTION_SCREEN $scenario $dimensions"
  sha256sum "$root/motion.jpg"
  echo "WEAVE_MOTION_SCREEN_${scenario}_BEGIN"
  base64 -w 120 "$root/motion.jpg"
  echo "WEAVE_MOTION_SCREEN_${scenario}_END"
  before="$(awk '{print $14+$15}' "/proc/$pid/stat")"
  sleep 2
  after="$(awk '{print $14+$15}' "/proc/$pid/stat")"
  echo "WEAVE_MOTION_IDLE_TICKS $scenario $((after-before)) over_2s"
  xdotool windowfocus "$window"
  xdotool key --clearmodifiers ctrl+q
  stopped=0
  for _ in $(seq 1 100); do
    if ! kill -0 "$pid" 2>/dev/null; then stopped=1; break; fi
    sleep 0.1
  done
  test "$stopped" = 1
  wait "$pid"
  pid=''
  rm -rf -- "$root"
  root=''
done
