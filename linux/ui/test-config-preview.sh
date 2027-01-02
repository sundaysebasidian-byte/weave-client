#!/usr/bin/env bash
set -Eeuo pipefail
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
trap 'rc=$?; echo "WEAVE_CONFIG_PREVIEW_FAILURE line=$LINENO status=$rc" >&2; if [[ -f "$work/preview.log" ]]; then cat "$work/preview.log" >&2; fi' ERR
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
reordered="$work/weave-reordered-template.yaml"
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
printf '%s\r\n' 'dns:' '  enable: false' '' 'mode: direct' 'log-level: error' 'allow-lan: false' 'bind-address: 127.0.0.1' 'tun:' '  enable: false' 'ipv6: false' >"$reordered"
printf '%s' 'mixed-port: 42424' >>"$reordered"
cat "$valid" >"$bad"
printf '%s\n' 'secret: TEST_ONLY' >>"$bad"
head -c 257 /dev/zero | tr '\000' x >"$large"
input_before="$(sha256sum "$valid" "$reordered" "$bad" "$large")"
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
  local path="$1" expected="$2" selection="${3:-$2}" previous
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
  test "$(grep '^WEAVE_CONFIG_FILE_SELECTION ' "$work/preview.log" | tail -n 1)" = "WEAVE_CONFIG_FILE_SELECTION $selection"
  kill "$clip_pid" 2>/dev/null || true; wait "$clip_pid" 2>/dev/null || true
  clip_pid=''
  sleep .3
}
select_file "$valid" verified
select_file "$reordered" verified verified-reordered
select_file "$bad" unsupported
select_file "$large" too-large
echo WEAVE_CONFIG_CHOOSER_STAGE cancel
previous="$(grep -c "^WEAVE_CONFIG_FILE_PREVIEW_RESULT " "$work/preview.log" || true)"
open_chooser
xdotool key --clearmodifiers Escape
wait_result cancelled "$previous"
test "$(app_state)" = "$app_before"
test "$(sha256sum "$valid" "$reordered" "$bad" "$large")" = "$input_before"
for forbidden in TEST_ONLY "$valid" "$reordered" "$bad" "$large"; do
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

# Separate explicit typed template persistence, with V1 label data untouched.
template_dir="$XDG_CONFIG_HOME/weave-linux-prototype/template-data"
template_file="$template_dir/templates"
label_file="$XDG_CONFIG_HOME/weave-linux-prototype/catalog-data/catalog"
label_state() {
  if [[ -f "$label_file" ]]; then sha256sum "$label_file"; else printf 'no-v1-label-file\n'; fi
}
label_before="$(label_state)"
# Cancelled/unsupported/built-in previews cannot authorize a save.
xdotool windowfocus "$window"
xdotool key --clearmodifiers alt+s
sleep .2
test ! -e "$template_dir"
wait_marker() {
  local marker="$1"
  for _ in $(seq 1 100); do
    if grep -Fxq "$marker" "$work/preview.log"; then return 0; fi
    if ! kill -0 "$pid" 2>/dev/null; then
      cat "$work/preview.log" >&2
      echo "application exited while waiting for: $marker" >&2
      return 1
    fi
    sleep .1
  done
  cat "$work/preview.log"
  echo "missing expected typed template marker: $marker" >&2
  return 1
}
xdotool key --clearmodifiers alt+m
wait_marker 'WEAVE_TEMPLATE_LIST_READY count=0'
test ! -e "$template_dir"
select_file "$reordered" verified verified-reordered
xdotool windowfocus "$window"
xdotool key --clearmodifiers alt+s
wait_marker 'WEAVE_TEMPLATE_SAVE_OK count=1'
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42424\n') "$template_file"
test "$(stat -c %a "$template_dir")" = 700
test "$(stat -c %a "$template_file")" = 600
test "$(label_state)" = "$label_before"
echo 'WEAVE_TEMPLATE_NATIVE_EXPLICIT_SAVE_OK exact-private-port-only'
echo 'WEAVE_LOCAL_IMPORT_NORMALIZED_NATIVE_OK reordered-crlf-no-final-newline canonical-saved-port'

close_app() {
  xdotool windowfocus "$window"
  xdotool key --clearmodifiers ctrl+q
  for _ in $(seq 1 100); do
    if ! kill -0 "$pid" 2>/dev/null; then break; fi
    sleep .1
  done
  if kill -0 "$pid" 2>/dev/null; then
    echo 'ordinary application close did not finish' >&2
    return 1
  fi
  wait "$pid"
  pid=''
}
restart_app() {
  local phase="$1"
  mv "$work/preview.log" "$work/$phase-prior.log"
  env -u GSK_RENDERER WEAVE_UI_SMOKE=config-preview "$binary" >"$work/preview.log" 2>&1 &
  pid=$!
  for _ in $(seq 1 100); do
    if grep -Fq 'WEAVE_UI_SMOKE_OK page=diagnostics' "$work/preview.log"; then break; fi
    kill -0 "$pid"
    sleep .1
  done
  grep -Fq 'WEAVE_UI_SMOKE_OK page=diagnostics' "$work/preview.log"
  mapfile -t windows < <(xdotool search --onlyvisible --name '^Weave Linux$')
  test "${#windows[@]}" = 1
  window="${windows[0]}"
  xdotool windowfocus "$window"
}
close_app
restart_app saved
xdotool key --clearmodifiers alt+m
wait_marker 'WEAVE_TEMPLATE_LIST_READY count=1'
sleep .3
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42424\n') "$template_file"
# Use the actual selected saved template, not the built-in example.
apply_before="$(app_state)"
xdotool key --clearmodifiers alt+u
wait_marker 'WEAVE_TEMPLATE_APPLY_RENDER_OK port=42424'
wait_marker 'WEAVE_TEMPLATE_APPLY_OK port=42424'
wait_marker WEAVE_TEMPLATE_APPLY_READY
sleep .3
test "$(app_state)" = "$apply_before"
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42424\n') "$template_file"
if command -v import >/dev/null && command -v convert >/dev/null; then
  if timeout 3s import -window "$window" "$work/template-list.png" && timeout 3s convert "$work/template-list.png" -strip -quality 78 "$work/template-list.jpg"; then
    echo WEAVE_TEMPLATE_LIST_SCREEN_BEGIN
    base64 -w 120 "$work/template-list.jpg"
    echo WEAVE_TEMPLATE_LIST_SCREEN_END
  fi
fi
xdotool windowfocus "$window"
xdotool key --clearmodifiers alt+d
wait_marker WEAVE_TEMPLATE_DELETE_KEY_CAPTURED
wait_marker 'WEAVE_TEMPLATE_DELETE_ACTION ready=true selected=true'
wait_marker WEAVE_TEMPLATE_DELETE_REVIEW_OK
# Repeating the review shortcut still must not confirm deletion.
xdotool key --clearmodifiers alt+d
sleep .25
if grep -Fxq WEAVE_TEMPLATE_DELETE_DISPATCH "$work/preview.log"; then exit 1; fi
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42424\n') "$template_file"
sleep .3
xdotool key --clearmodifiers space
wait_marker WEAVE_TEMPLATE_DELETE_DISPATCH
wait_marker 'WEAVE_TEMPLATE_DELETE_OK count=0'
wait_marker WEAVE_TEMPLATE_APPLY_RENDER_CLEARED
wait_marker WEAVE_TEMPLATE_APPLY_CLEARED
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n') "$template_file"
close_app
restart_app deleted
xdotool key --clearmodifiers alt+m
wait_marker 'WEAVE_TEMPLATE_LIST_READY count=0'
sleep .3
manual_port() {
  local prior count
  prior="$(grep -c '^WEAVE_TEMPLATE_MANUAL_ENTRY_FOCUSED
manual_port 0
xdotool key --clearmodifiers alt+r
wait_marker WEAVE_TEMPLATE_MANUAL_INVALID
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n') "$template_file"
manual_port 42426
xdotool key --clearmodifiers alt+r
wait_marker 'WEAVE_TEMPLATE_MANUAL_REVIEW create'
xdotool key --clearmodifiers alt+r
sleep .25
if grep -Fxq 'WEAVE_TEMPLATE_MANUAL_DISPATCH create' "$work/preview.log"; then exit 1; fi
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n') "$template_file"
xdotool key --clearmodifiers space
wait_marker 'WEAVE_TEMPLATE_MANUAL_COMMITTED create'
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42426\n') "$template_file"
close_app
restart_app manual-created
xdotool key --clearmodifiers alt+m
wait_marker 'WEAVE_TEMPLATE_LIST_READY count=1'
sleep .3
xdotool key --clearmodifiers alt+u
wait_marker 'WEAVE_TEMPLATE_APPLY_OK port=42426'
manual_port 42426
xdotool key --clearmodifiers alt+r
wait_marker WEAVE_TEMPLATE_MANUAL_DUPLICATE
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42426\n') "$template_file"
manual_port 42427
xdotool key --clearmodifiers alt+e
wait_marker 'WEAVE_TEMPLATE_MANUAL_REVIEW replace'
xdotool key --clearmodifiers alt+e
sleep .25
if grep -Fxq 'WEAVE_TEMPLATE_MANUAL_DISPATCH replace' "$work/preview.log"; then exit 1; fi
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42426\n') "$template_file"
xdotool key --clearmodifiers space
wait_marker 'WEAVE_TEMPLATE_MANUAL_COMMITTED replace'
wait_marker WEAVE_TEMPLATE_APPLY_CLEARED
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42427\n') "$template_file"
close_app
restart_app manual-replaced
xdotool key --clearmodifiers alt+m
wait_marker 'WEAVE_TEMPLATE_LIST_READY count=1'
sleep .3
xdotool key --clearmodifiers alt+u
wait_marker 'WEAVE_TEMPLATE_APPLY_OK port=42427'
xdotool key --clearmodifiers alt+d
wait_marker WEAVE_TEMPLATE_DELETE_REVIEW_OK
xdotool key --clearmodifiers space
wait_marker 'WEAVE_TEMPLATE_DELETE_OK count=0'
close_app
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n') "$template_file"
echo 'WEAVE_TEMPLATE_MANUAL_NATIVE_GREEN actual-entry invalid-duplicate explicit-review-create-restart-apply replace-restart-apply-delete unchanged-v1'
test "$(label_state)" = "$label_before"
test "$(sha256sum "$valid" "$reordered" "$bad" "$large")" = "$input_before"
for log in "$work/preview.log" "$work/saved-prior.log" "$work/deleted-prior.log" "$work/manual-created-prior.log" "$work/manual-replaced-prior.log"; do
  grep '^WEAVE_TEMPLATE_' "$log"
done
echo 'WEAVE_TEMPLATE_NATIVE_GREEN verified-file explicit-save ordinary-close restart-list delete-review confirm-delete restart-empty unchanged-v1-and-input'
echo 'WEAVE_TEMPLATE_APPLY_NATIVE_GREEN saved-selection exact-typed-preview unchanged-private-state clear-on-delete no-connection'
 "$work/preview.log" || true)"
  xdotool windowfocus "$window"
  xdotool key --clearmodifiers alt+n
  for _ in $(seq 1 100); do
    count="$(grep -c '^WEAVE_TEMPLATE_MANUAL_ENTRY_FOCUSED
manual_port 0
xdotool key --clearmodifiers alt+r
wait_marker WEAVE_TEMPLATE_MANUAL_INVALID
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n') "$template_file"
manual_port 42426
xdotool key --clearmodifiers alt+r
wait_marker 'WEAVE_TEMPLATE_MANUAL_REVIEW create'
xdotool key --clearmodifiers alt+r
sleep .25
if grep -Fxq 'WEAVE_TEMPLATE_MANUAL_DISPATCH create' "$work/preview.log"; then exit 1; fi
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n') "$template_file"
xdotool key --clearmodifiers space
wait_marker 'WEAVE_TEMPLATE_MANUAL_COMMITTED create'
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42426\n') "$template_file"
close_app
restart_app manual-created
xdotool key --clearmodifiers alt+m
wait_marker 'WEAVE_TEMPLATE_LIST_READY count=1'
sleep .3
xdotool key --clearmodifiers alt+u
wait_marker 'WEAVE_TEMPLATE_APPLY_OK port=42426'
manual_port 42426
xdotool key --clearmodifiers alt+r
wait_marker WEAVE_TEMPLATE_MANUAL_DUPLICATE
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42426\n') "$template_file"
manual_port 42427
xdotool key --clearmodifiers alt+e
wait_marker 'WEAVE_TEMPLATE_MANUAL_REVIEW replace'
xdotool key --clearmodifiers alt+e
sleep .25
if grep -Fxq 'WEAVE_TEMPLATE_MANUAL_DISPATCH replace' "$work/preview.log"; then exit 1; fi
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42426\n') "$template_file"
xdotool key --clearmodifiers space
wait_marker 'WEAVE_TEMPLATE_MANUAL_COMMITTED replace'
wait_marker WEAVE_TEMPLATE_APPLY_CLEARED
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42427\n') "$template_file"
close_app
restart_app manual-replaced
xdotool key --clearmodifiers alt+m
wait_marker 'WEAVE_TEMPLATE_LIST_READY count=1'
sleep .3
xdotool key --clearmodifiers alt+u
wait_marker 'WEAVE_TEMPLATE_APPLY_OK port=42427'
xdotool key --clearmodifiers alt+d
wait_marker WEAVE_TEMPLATE_DELETE_REVIEW_OK
xdotool key --clearmodifiers space
wait_marker 'WEAVE_TEMPLATE_DELETE_OK count=0'
close_app
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n') "$template_file"
echo 'WEAVE_TEMPLATE_MANUAL_NATIVE_GREEN actual-entry invalid-duplicate explicit-review-create-restart-apply replace-restart-apply-delete unchanged-v1'
test "$(label_state)" = "$label_before"
test "$(sha256sum "$valid" "$reordered" "$bad" "$large")" = "$input_before"
for log in "$work/preview.log" "$work/saved-prior.log" "$work/deleted-prior.log" "$work/manual-created-prior.log" "$work/manual-replaced-prior.log"; do
  grep '^WEAVE_TEMPLATE_' "$log"
done
echo 'WEAVE_TEMPLATE_NATIVE_GREEN verified-file explicit-save ordinary-close restart-list delete-review confirm-delete restart-empty unchanged-v1-and-input'
echo 'WEAVE_TEMPLATE_APPLY_NATIVE_GREEN saved-selection exact-typed-preview unchanged-private-state clear-on-delete no-connection'
 "$work/preview.log" || true)"
    [[ "$count" -gt "$prior" ]] && break
    if ! kill -0 "$pid" 2>/dev/null; then cat "$work/preview.log"; return 1; fi
    sleep .1
  done
  test "$count" = "$((prior+1))"
  xdotool key --clearmodifiers ctrl+a
  xdotool type --clearmodifiers --delay 20 "$1"
}
manual_port 0
xdotool key --clearmodifiers alt+r
wait_marker WEAVE_TEMPLATE_MANUAL_INVALID
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n') "$template_file"
manual_port 42426
xdotool key --clearmodifiers alt+r
wait_marker 'WEAVE_TEMPLATE_MANUAL_REVIEW create'
xdotool key --clearmodifiers alt+r
sleep .25
if grep -Fxq 'WEAVE_TEMPLATE_MANUAL_DISPATCH create' "$work/preview.log"; then exit 1; fi
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n') "$template_file"
xdotool key --clearmodifiers space
wait_marker 'WEAVE_TEMPLATE_MANUAL_COMMITTED create'
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42426\n') "$template_file"
close_app
restart_app manual-created
xdotool key --clearmodifiers alt+m
wait_marker 'WEAVE_TEMPLATE_LIST_READY count=1'
sleep .3
xdotool key --clearmodifiers alt+u
wait_marker 'WEAVE_TEMPLATE_APPLY_OK port=42426'
manual_port 42426
xdotool key --clearmodifiers alt+r
wait_marker WEAVE_TEMPLATE_MANUAL_DUPLICATE
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42426\n') "$template_file"
manual_port 42427
xdotool key --clearmodifiers alt+e
wait_marker 'WEAVE_TEMPLATE_MANUAL_REVIEW replace'
xdotool key --clearmodifiers alt+e
sleep .25
if grep -Fxq 'WEAVE_TEMPLATE_MANUAL_DISPATCH replace' "$work/preview.log"; then exit 1; fi
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42426\n') "$template_file"
xdotool key --clearmodifiers space
wait_marker 'WEAVE_TEMPLATE_MANUAL_COMMITTED replace'
wait_marker WEAVE_TEMPLATE_APPLY_CLEARED
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42427\n') "$template_file"
close_app
restart_app manual-replaced
xdotool key --clearmodifiers alt+m
wait_marker 'WEAVE_TEMPLATE_LIST_READY count=1'
sleep .3
xdotool key --clearmodifiers alt+u
wait_marker 'WEAVE_TEMPLATE_APPLY_OK port=42427'
xdotool key --clearmodifiers alt+d
wait_marker WEAVE_TEMPLATE_DELETE_REVIEW_OK
xdotool key --clearmodifiers space
wait_marker 'WEAVE_TEMPLATE_DELETE_OK count=0'
close_app
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n') "$template_file"
echo 'WEAVE_TEMPLATE_MANUAL_NATIVE_GREEN actual-entry invalid-duplicate explicit-review-create-restart-apply replace-restart-apply-delete unchanged-v1'
test "$(label_state)" = "$label_before"
test "$(sha256sum "$valid" "$reordered" "$bad" "$large")" = "$input_before"
for log in "$work/preview.log" "$work/saved-prior.log" "$work/deleted-prior.log" "$work/manual-created-prior.log" "$work/manual-replaced-prior.log"; do
  grep '^WEAVE_TEMPLATE_' "$log"
done
echo 'WEAVE_TEMPLATE_NATIVE_GREEN verified-file explicit-save ordinary-close restart-list delete-review confirm-delete restart-empty unchanged-v1-and-input'
echo 'WEAVE_TEMPLATE_APPLY_NATIVE_GREEN saved-selection exact-typed-preview unchanged-private-state clear-on-delete no-connection'
