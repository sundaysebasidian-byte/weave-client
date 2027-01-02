#!/usr/bin/env bash
set -euo pipefail
binary="$(realpath linux/ui/target/debug/weave-linux-desktop)"
work="$(mktemp -d "${TMPDIR:-/tmp}/weave-linux-smoke.XXXXXXXX")"
pid=''
clip_pid=''
cleanup() {
  if [[ -n "$clip_pid" ]]; then kill "$clip_pid" 2>/dev/null || true; wait "$clip_pid" 2>/dev/null || true; fi
  if [[ -n "$pid" ]]; then kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; fi
  rm -rf -- "$work"
}
trap cleanup EXIT
export XDG_CONFIG_HOME="$work/config" XDG_DATA_HOME="$work/data" XDG_CACHE_HOME="$work/cache" GSETTINGS_BACKEND=memory GDK_BACKEND=x11 WEAVE_SMOKE_ROOT="$work"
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

# Actual native chooser journey. Only fresh, non-secret synthetic data is used.
valid="$work/weave-valid-template.yaml"
bad="$work/weave-unsupported-template.yaml"
large="$work/weave-oversize-template.yaml"
cat >"$valid" <<'YAML'
mixed-port: 42424
allow-lan: false
bind-address: 127.0.0.1
mode: direct
log-level: error
ipv6: false
tun:
  enable: false
dns:
  enable: false
YAML
cat "$valid" >"$bad"
printf '%s\n' 'secret: TEST_ONLY' >>"$bad"
head -c 257 /dev/zero | tr '\000' x >"$large"
input_before="$(sha256sum "$valid" "$bad" "$large")"
app_state() {
  if [[ -d "$XDG_CONFIG_HOME/weave-linux-prototype" ]]; then
    find "$XDG_CONFIG_HOME/weave-linux-prototype" -type f -print0 | sort -z | xargs -0 -r sha256sum
  else
    printf 'no-app-config-directory\n'
  fi
}
app_before="$(app_state)"
open_chooser() {
  xdotool windowfocus "$window"
  xdotool key --clearmodifiers alt+o
  chooser=''
  for _ in $(seq 1 80); do
    chooser="$(xdotool search --onlyvisible --name '^选择本地配置文件$' 2>/dev/null | head -n1 || true)"
    [[ -n "$chooser" ]] && break
    kill -0 "$pid"
    sleep .1
  done
  test -n "$chooser"
  xdotool windowfocus "$chooser"
  # Wait for the chooser's initial location/list focus to settle.
  sleep .5
}
wait_result() {
  local expected="$1" previous="$2" actual
  for _ in $(seq 1 80); do
    actual="$(grep "^WEAVE_CONFIG_FILE_PREVIEW_RESULT " "$work/preview.log" | tail -n +$((previous+1)) | head -n1 || true)"
    if [[ "$actual" == "WEAVE_CONFIG_FILE_PREVIEW_RESULT $expected" ]]; then return 0; fi
    if [[ -n "$actual" ]]; then echo "unexpected fixed result: $actual" >&2; cat "$work/preview.log"; return 1; fi
    kill -0 "$pid"
    sleep .1
  done
  echo "WEAVE_CONFIG_CHOOSER_STAGE timeout-$expected" >&2
  cat "$work/preview.log"
  if command -v import >/dev/null && command -v convert >/dev/null && [[ -n "$chooser" ]]; then
    if timeout 3s import -window "$chooser" "$work/failure.png" 2>/dev/null; then
      timeout 3s convert "$work/failure.png" -strip -quality 70 "$work/failure.jpg"
      echo WEAVE_CONFIG_CHOOSER_FAILURE_SCREEN_BEGIN
      base64 -w 120 "$work/failure.jpg"
      echo WEAVE_CONFIG_CHOOSER_FAILURE_SCREEN_END
    fi
  fi
  return 1
}
select_file() {
  local path="$1" expected="$2" previous
  previous="$(grep -c "^WEAVE_CONFIG_FILE_PREVIEW_RESULT " "$work/preview.log" || true)"
  echo "WEAVE_CONFIG_CHOOSER_STAGE select-$expected"
  open_chooser
  # GTK documents slash as the location-popup binding; unlike Ctrl+L,
  # it does not toggle an already-visible location entry closed.
  xdotool key --clearmodifiers slash
  sleep .2
  xdotool key --clearmodifiers ctrl+a
  # Atomic paste prevents filename autocomplete from editing a partly typed path.
  # The clipboard exists only in the disposable Xvfb session.
  printf '%s' "$path" | xclip -selection clipboard -in -quiet >/dev/null 2>&1 &
  clip_pid=$!
  sleep .15
  kill -0 "$clip_pid"
  xdotool key --clearmodifiers ctrl+v
  sleep .25
  xdotool key --clearmodifiers Return
  # Some GTK versions move back to the file list on the first Enter.
  # Only activate the same still-visible chooser, and only if no result arrived.
  sleep .6
  if [[ "$(grep -c "^WEAVE_CONFIG_FILE_PREVIEW_RESULT " "$work/preview.log" || true)" == "$previous" ]] &&
     xdotool search --onlyvisible --name '^选择本地配置文件$' 2>/dev/null | grep -Fxq "$chooser"; then
    xdotool windowfocus "$chooser"
    xdotool key --clearmodifiers Return
  fi
  wait_result "$expected" "$previous"
  grep -Fxq "WEAVE_CONFIG_FILE_SELECTION $expected" "$work/preview.log"
  kill "$clip_pid" 2>/dev/null || true; wait "$clip_pid" 2>/dev/null || true
  clip_pid=''
  sleep .3
}
select_file "$valid" verified
select_file "$bad" unsupported
select_file "$large" too-large
echo WEAVE_CONFIG_CHOOSER_STAGE cancel
previous="$(grep -c "^WEAVE_CONFIG_FILE_PREVIEW_RESULT " "$work/preview.log" || true)"
open_chooser
xdotool key --clearmodifiers Escape
wait_result cancelled "$previous"
test "$(app_state)" = "$app_before"
test "$(sha256sum "$valid" "$bad" "$large")" = "$input_before"
for forbidden in TEST_ONLY "$valid" "$bad" "$large"; do
  if grep -Fq "$forbidden" "$work/preview.log"; then
    echo 'unexpected raw input in application output' >&2
    exit 1
  fi
done
# Desktop chooser history is isolated in this disposable XDG_DATA_HOME.
# Weave does not manage or purge a real user's desktop recent-file list.
grep '^WEAVE_CONFIG_FILE_SELECTION ' "$work/preview.log"
grep '^WEAVE_CONFIG_FILE_PREVIEW_RESULT ' "$work/preview.log"
echo 'WEAVE_CONFIG_FILE_PREVIEW_NATIVE_GREEN actual-chooser verified-unsupported-oversize-cancel unchanged-input-and-app-state'
