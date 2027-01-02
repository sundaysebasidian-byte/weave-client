#!/usr/bin/env bash
set -euo pipefail
binary="$(realpath linux/ui/target/debug/weave-linux-desktop)"
work="$(mktemp -d "${TMPDIR:-/tmp}/weave-linux-smoke.XXXXXXXX")"
pid=''
cleanup() {
  if [[ -n "$pid" ]]; then kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; fi
  rm -rf -- "$work"
}
trap cleanup EXIT
export XDG_CONFIG_HOME="$work/config" GDK_BACKEND=x11 WEAVE_SMOKE_ROOT="$work"
(umask 077; printf '%s\n' 'WEAVE_LINUX_SYNTHETIC_TEST_ONLY' >"$work/test-only")
env -u GSK_RENDERER WEAVE_UI_SMOKE=config-preview "$binary" >"$work/preview.log" 2>&1 &
pid=$!
for _ in $(seq 1 100); do
  if grep -Fq 'WEAVE_UI_SMOKE_OK' "$work/preview.log"; then break; fi
  if ! kill -0 "$pid" 2>/dev/null; then break; fi
  sleep .1
done
cat "$work/preview.log"
grep -Fq 'WEAVE_UI_SMOKE_OK page=diagnostics' "$work/preview.log"
grep -Fxq 'WEAVE_CONFIG_PREVIEW_ADVERSE_OK unsupported-field restricted-value oversize no-input-echo' "$work/preview.log"
grep -Fxq 'WEAVE_CONFIG_PREVIEW_NATIVE_OK typed-canonical-encoding read-only-no-execution' "$work/preview.log"
mapfile -t windows < <(xdotool search --onlyvisible --name '^Weave Linux$')
test "${#windows[@]}" = 1
window="${windows[0]}"
xdotool windowfocus "$window"
state() {
  if [[ -d "$XDG_CONFIG_HOME" ]]; then
    find "$XDG_CONFIG_HOME" -type f -print0 | sort -z | xargs -0 -r sha256sum
  else
    printf 'no-config-directory\n'
  fi
}
before="$(state)"
previous="$(grep -c '^WEAVE_CONFIG_PREVIEW_NATIVE_OK' "$work/preview.log")"
xdotool key --clearmodifiers alt+p
for _ in $(seq 1 30); do
  current="$(grep -c '^WEAVE_CONFIG_PREVIEW_NATIVE_OK' "$work/preview.log")"
  [[ "$current" -gt "$previous" ]] && break
  sleep .1
done
test "$current" -eq "$((previous+1))"
test "$(state)" = "$before"
if command -v import >/dev/null && command -v convert >/dev/null; then
  import -window "$window" "$work/preview.png"
  convert "$work/preview.png" -strip -quality 78 "$work/preview.jpg"
  echo WEAVE_CONFIG_PREVIEW_SCREEN_BEGIN
  base64 -w 120 "$work/preview.jpg"
  echo WEAVE_CONFIG_PREVIEW_SCREEN_END
fi
echo "WEAVE_CONFIG_PREVIEW_OS_INPUT_OK Alt+P unchanged-local-state"
