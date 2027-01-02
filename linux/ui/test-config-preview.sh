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
mkdir -m 700 "$work/home"
export HOME="$work/home" XDG_CONFIG_HOME="$work/config" XDG_DATA_HOME="$work/data" XDG_CACHE_HOME="$work/cache" GSETTINGS_BACKEND=memory GDK_BACKEND=x11 WEAVE_SMOKE_ROOT="$work"
(umask 077; printf '%s\n' 'WEAVE_LINUX_SYNTHETIC_TEST_ONLY' >"$work/test-only")
env -u GSK_RENDERER WEAVE_UI_SMOKE=config-preview "$binary" >"$work/preview.log" 2>&1 &
pid=$!
for _ in $(seq 1 100); do
  if grep -Fq 'WEAVE_UI_SMOKE_OK' "$work/preview.log"; then break; fi
  if ! kill -0 "$pid" 2>/dev/null; then break; fi
  sleep .1
done
cat "$work/preview.log"
grep -Fq 'WEAVE_UI_SMOKE_OK page=configuration' "$work/preview.log"
grep -Fxq 'WEAVE_CONFIG_PREVIEW_ADVERSE_OK unsupported-field restricted-value oversize no-input-echo' "$work/preview.log"
grep -Fxq 'WEAVE_CONFIG_PREVIEW_NATIVE_OK typed-canonical-encoding read-only-no-execution' "$work/preview.log"
mapfile -t windows < <(xdotool search --onlyvisible --name '^Weave Linux$')
test "${#windows[@]}" = 1
window="${windows[0]}"
xdotool windowfocus "$window"
# Actual dedicated navigation, with configuration no longer in diagnostics.
navigate() {
  local key="$1" page="$2" before count
  before="$(grep -Fxc "WEAVE_NATIVE_NAV $page" "$work/preview.log" || true)"
  xdotool key --clearmodifiers "$key"
  for _ in $(seq 1 80); do
    count="$(grep -Fxc "WEAVE_NATIVE_NAV $page" "$work/preview.log" || true)"
    [[ "$count" -gt "$before" ]] && break
    if ! kill -0 "$pid" 2>/dev/null; then cat "$work/preview.log"; return 1; fi
    sleep .1
  done
  test "$count" = "$((before+1))"
}
navigate alt+5 diagnostics
navigate alt+6 configuration
echo WEAVE_CONFIGURATION_PAGE_NAV_NATIVE_OK actual-alt5-alt6 distinct-diagnostics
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
template_previous="$template_dir/templates.previous"
without_template_prior() { grep -vF "  $template_previous" || true; }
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
test "$(stat -c %a "$template_previous")" = 600
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n') "$template_previous"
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
  local phase="$1" mode="${2:-config-preview}" page=configuration
  [[ "$mode" != template-remembered ]] || page=home
  mv "$work/preview.log" "$work/$phase-prior.log"
  env -u GSK_RENDERER WEAVE_UI_SMOKE="$mode" "$binary" >"$work/preview.log" 2>&1 &
  pid=$!
  for _ in $(seq 1 100); do
    if grep -Fq "WEAVE_UI_SMOKE_OK page=$page" "$work/preview.log"; then break; fi
    if ! kill -0 "$pid" 2>/dev/null; then cat "$work/preview.log"; return 1; fi
    sleep .1
  done
  grep -Fq "WEAVE_UI_SMOKE_OK page=$page" "$work/preview.log"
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
# Actual selected template appears on the normal Connection page. Recheck
# the exact saved snapshot and fixed installed-custody status without launch.
home_before="$(app_state)"
navigate alt+1 home
xdotool windowfocus "$window"
xdotool key --clearmodifiers alt+j
wait_marker 'WEAVE_HOME_TEMPLATE_READY port=42424 core=Missing read-only-no-execution'
test "$(app_state)" = "$home_before"
wait_new_marker() {
  local marker="$1" prior="$2" count
  for _ in $(seq 1 100); do
    count="$(grep -Fxc "$marker" "$work/preview.log" || true)"
    if [[ "$count" -gt "$prior" ]]; then test "$count" = "$((prior+1))"; return; fi
    kill -0 "$pid" || { cat "$work/preview.log" >&2; return 1; }
    sleep .1
  done
  cat "$work/preview.log" >&2; return 1
}
# Ordinary keyboard re-entry confirms the saved snapshot, not the core.
current_marker='WEAVE_HOME_SELECTION_REFRESH_CURRENT port=42424 exact-read-only'
current_before="$(grep -Fxc "$current_marker" "$work/preview.log" || true)"
navigate alt+5 diagnostics
navigate alt+1 home
wait_new_marker "$current_marker" "$current_before"
test "$(app_state)" = "$home_before"
# A second cooperative writer changes only this synthetic local fixture
# while the connection page is not showing. Use an atomic private replace.
navigate alt+5 diagnostics
(umask 077; printf 'WEAVE_LOCAL_TEMPLATES_V1\n42424\n42425\n' >"$template_dir/.r32-external")
mv -T -- "$template_dir/.r32-external" "$template_file"
outside_state="$(app_state)"
navigate alt+1 home
wait_marker 'WEAVE_HOME_SELECTION_REFRESH_STALE exact-read-only'
wait_marker WEAVE_HOME_TEMPLATE_CLEARED
wait_marker WEAVE_TEMPLATE_APPLY_RENDER_CLEARED
test "$(app_state)" = "$outside_state"
ready_before="$(grep -c '^WEAVE_HOME_TEMPLATE_READY ' "$work/preview.log")"
xdotool key --clearmodifiers alt+j
sleep .2
test "$(grep -c '^WEAVE_HOME_TEMPLATE_READY ' "$work/preview.log")" = "$ready_before"
# Restore the exact original test fixture through the same external
# replace, then require explicit list refresh and re-apply (not auto-use).
navigate alt+6 configuration
(umask 077; printf 'WEAVE_LOCAL_TEMPLATES_V1\n42424\n' >"$template_dir/.r32-external")
mv -T -- "$template_dir/.r32-external" "$template_file"
test "$(app_state)" = "$home_before"
list_before="$(grep -Fxc 'WEAVE_TEMPLATE_LIST_READY count=1' "$work/preview.log")"
xdotool key --clearmodifiers alt+m
wait_new_marker 'WEAVE_TEMPLATE_LIST_READY count=1' "$list_before"
sleep .3
apply_count="$(grep -Fxc 'WEAVE_TEMPLATE_APPLY_OK port=42424' "$work/preview.log")"
xdotool key --clearmodifiers alt+u
wait_new_marker 'WEAVE_TEMPLATE_APPLY_OK port=42424' "$apply_count"
current_before="$(grep -Fxc "$current_marker" "$work/preview.log")"
navigate alt+1 home
wait_new_marker "$current_marker" "$current_before"
test "$(app_state)" = "$home_before"
echo WEAVE_HOME_SELECTION_REFRESH_NATIVE_GREEN real-navigation current-stale-explicit-reapply no-write-no-core
navigate alt+6 configuration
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
wait_marker WEAVE_HOME_TEMPLATE_CLEARED
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n') "$template_file"
navigate alt+1 home
previous="$(grep -c '^WEAVE_HOME_TEMPLATE_READY ' "$work/preview.log")"
xdotool key --clearmodifiers alt+j
sleep .25
test "$(grep -c '^WEAVE_HOME_TEMPLATE_READY ' "$work/preview.log")" = "$previous"
echo WEAVE_HOME_TEMPLATE_NATIVE_GREEN actual-saved-selection home-readiness unchanged-state delete-clears no-execution
close_app
restart_app deleted
xdotool key --clearmodifiers alt+m
wait_marker 'WEAVE_TEMPLATE_LIST_READY count=0'
sleep .3
manual_port() {
  local prior count
  prior="$(grep -Fxc 'WEAVE_TEMPLATE_MANUAL_ENTRY_FOCUSED' "$work/preview.log" || true)"
  xdotool windowfocus "$window"
  xdotool key --clearmodifiers alt+n
  for _ in $(seq 1 100); do
    count="$(grep -Fxc 'WEAVE_TEMPLATE_MANUAL_ENTRY_FOCUSED' "$work/preview.log" || true)"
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
exported="$HOME/weave-local-direct.yaml"
test ! -e "$exported"
open_export_chooser() {
  xdotool windowfocus "$window"
  xdotool key --clearmodifiers alt+x
  save_chooser=''
  for _ in $(seq 1 100); do
    save_chooser="$(xdotool search --onlyvisible --name '^保存本地直连模板$' 2>/dev/null | head -n1 || true)"
    [[ -n "$save_chooser" ]] && break
    if ! kill -0 "$pid" 2>/dev/null; then cat "$work/preview.log"; return 1; fi
    sleep .1
  done
  test -n "$save_chooser"
  xdotool windowfocus "$save_chooser"
  sleep .4
}
export_before="$(app_state)"
open_export_chooser
xdotool key --clearmodifiers Escape
wait_marker WEAVE_TEMPLATE_EXPORT_CANCELLED
test ! -e "$exported"
test "$(app_state)" = "$export_before"
open_export_chooser
# Explicit native Save action in the isolated synthetic home, with the
# displayed default name. No accepted overwrite or programmatic response.
xdotool key --clearmodifiers Return
sleep .6
if xdotool search --onlyvisible --name '^保存本地直连模板$' 2>/dev/null | grep -Fxq "$save_chooser"; then
  xdotool windowfocus "$save_chooser";xdotool key --clearmodifiers Return
fi
wait_marker 'WEAVE_TEMPLATE_EXPORT_DESTINATION exact-synthetic-file'
wait_marker 'WEAVE_TEMPLATE_EXPORT_NATIVE_OK port=42427 exact-private-new-file'
test "$(stat -c %a "$exported")" = 600
cmp <(sed 's/mixed-port: 42424/mixed-port: 42427/' "$valid") "$exported"
export_sha="$(sha256sum "$exported")"
test "$(app_state)" = "$export_before"
xdotool windowfocus "$window"
xdotool key --clearmodifiers alt+d
wait_marker WEAVE_TEMPLATE_DELETE_REVIEW_OK
xdotool key --clearmodifiers space
wait_marker 'WEAVE_TEMPLATE_DELETE_OK count=0'
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n') "$template_file"
# Actual reimport of the created canonical file through the same native chooser.
select_file "$exported" verified verified-exported
xdotool windowfocus "$window"
xdotool key --clearmodifiers alt+s
wait_marker 'WEAVE_TEMPLATE_SAVE_OK count=1'
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42427\n') "$template_file"
test "$(sha256sum "$exported")" = "$export_sha"
close_app
restart_app exported-reimported
xdotool key --clearmodifiers alt+m
wait_marker 'WEAVE_TEMPLATE_LIST_READY count=1'
sleep .3
xdotool key --clearmodifiers alt+u
wait_marker 'WEAVE_TEMPLATE_APPLY_OK port=42427'
remembered="$template_dir/remembered-selection"
test ! -e "$remembered"
navigate alt+1 home
xdotool key --clearmodifiers alt+y
wait_marker 'WEAVE_HOME_REMEMBER_COMMITTED port=42427 preview-only'
test "$(stat -c %a "$remembered")" = 600
cmp <(printf 'WEAVE_LOCAL_REMEMBERED_SELECTION_V1\n42427\nWEAVE_LOCAL_TEMPLATES_V1\n42427\n') "$remembered"
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42427\n') "$template_file"
close_app
restart_app remembered-first template-remembered
wait_marker 'WEAVE_HOME_REMEMBER_RESTORED port=42427 preview-only'
xdotool key --clearmodifiers alt+j
wait_marker 'WEAVE_HOME_TEMPLATE_READY port=42427 core=Missing read-only-no-execution'
xdotool key --clearmodifiers alt+g
wait_marker WEAVE_HOME_REMEMBER_FORGOTTEN
cmp <(printf 'WEAVE_LOCAL_REMEMBERED_SELECTION_V1\n') "$remembered"
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42427\n') "$template_file"
# Forget affects restart preference, not current preview. Actual check remains available.
previous="$(grep -Fxc 'WEAVE_HOME_TEMPLATE_READY port=42427 core=Missing read-only-no-execution' "$work/preview.log")"
xdotool key --clearmodifiers alt+j
for _ in $(seq 1 100); do
  current="$(grep -Fxc 'WEAVE_HOME_TEMPLATE_READY port=42427 core=Missing read-only-no-execution' "$work/preview.log")"
  [[ "$current" -gt "$previous" ]] && break
  sleep .1
done
test "$current" = "$((previous+1))"
close_app
restart_app remembered-forgotten template-remembered
wait_marker WEAVE_HOME_REMEMBER_ABSENT
xdotool key --clearmodifiers alt+j
sleep .2
if grep -q '^WEAVE_HOME_TEMPLATE_READY ' "$work/preview.log"; then exit 1; fi
navigate alt+6 configuration
xdotool key --clearmodifiers alt+m
wait_marker 'WEAVE_TEMPLATE_LIST_READY count=1'
sleep .3
xdotool key --clearmodifiers alt+u
wait_marker 'WEAVE_TEMPLATE_APPLY_OK port=42427'
navigate alt+1 home
xdotool key --clearmodifiers alt+y
wait_marker 'WEAVE_HOME_REMEMBER_COMMITTED port=42427 preview-only'
record_before="$(sha256sum "$remembered")"
navigate alt+6 configuration
xdotool key --clearmodifiers alt+d
wait_marker WEAVE_TEMPLATE_DELETE_REVIEW_OK
xdotool key --clearmodifiers space
wait_marker 'WEAVE_TEMPLATE_DELETE_OK count=0'
wait_marker WEAVE_HOME_TEMPLATE_CLEARED
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n') "$template_file"
test "$(sha256sum "$remembered")" = "$record_before"
close_app
restart_app remembered-stale template-remembered
wait_marker 'WEAVE_HOME_REMEMBER_STALE no-restore'
xdotool key --clearmodifiers alt+j
sleep .2
if grep -q '^WEAVE_HOME_TEMPLATE_READY ' "$work/preview.log"; then exit 1; fi
test "$(sha256sum "$remembered")" = "$record_before"
xdotool key --clearmodifiers alt+g
wait_marker WEAVE_HOME_REMEMBER_FORGOTTEN
cmp <(printf 'WEAVE_LOCAL_REMEMBERED_SELECTION_V1\n') "$remembered"
close_app
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n') "$template_file"
test "$(sha256sum "$exported")" = "$export_sha"
echo WEAVE_HOME_REMEMBER_NATIVE_GREEN explicit-opt-in restart-preview-only forget-current-preserved restart-absent delete-stale-refused explicit-forget no-execution
# Independent current-session undo journey after every previous gate.
restart_app undo-start
xdotool key --clearmodifiers alt+m
wait_marker 'WEAVE_TEMPLATE_LIST_READY count=0'
sleep .3
manual_port 42431
xdotool key --clearmodifiers alt+r
wait_marker 'WEAVE_TEMPLATE_MANUAL_REVIEW create'
xdotool key --clearmodifiers space
wait_marker 'WEAVE_TEMPLATE_MANUAL_COMMITTED create'
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42431\n') "$template_file"
before_undo="$(app_state)"
xdotool key --clearmodifiers alt+d
wait_marker WEAVE_TEMPLATE_DELETE_REVIEW_OK
xdotool key --clearmodifiers space
wait_marker 'WEAVE_TEMPLATE_DELETE_OK count=0'
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n') "$template_file"
after_delete="$(app_state)"
xdotool key --clearmodifiers alt+z
wait_marker WEAVE_TEMPLATE_UNDO_REVIEW
test "$(app_state)" = "$after_delete"
# Reverse Tab visits the real cancel button in the two-button action row.
xdotool key --clearmodifiers shift+Tab
xdotool key --clearmodifiers space
wait_marker WEAVE_TEMPLATE_UNDO_CANCELLED
test "$(app_state)" = "$after_delete"
undo_review_before="$(grep -Fxc WEAVE_TEMPLATE_UNDO_REVIEW "$work/preview.log")"
xdotool key --clearmodifiers alt+z
wait_new_marker WEAVE_TEMPLATE_UNDO_REVIEW "$undo_review_before"
xdotool key --clearmodifiers alt+z
sleep .2
if grep -Fxq WEAVE_TEMPLATE_UNDO_DISPATCH "$work/preview.log"; then exit 1; fi
test "$(app_state)" = "$after_delete"
xdotool key --clearmodifiers space
wait_marker 'WEAVE_TEMPLATE_UNDO_COMMITTED count=1'
test "$(app_state)" = "$before_undo"
# Replacement has a different exact inverse; do not silently reselect it.
manual_port 42432
xdotool key --clearmodifiers alt+e
wait_marker 'WEAVE_TEMPLATE_MANUAL_REVIEW replace'
xdotool key --clearmodifiers space
wait_marker 'WEAVE_TEMPLATE_MANUAL_COMMITTED replace'
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42432\n') "$template_file"
undo_review_before="$(grep -Fxc WEAVE_TEMPLATE_UNDO_REVIEW "$work/preview.log")"
xdotool key --clearmodifiers alt+z
wait_new_marker WEAVE_TEMPLATE_UNDO_REVIEW "$undo_review_before"
undo_done_before="$(grep -Fxc 'WEAVE_TEMPLATE_UNDO_COMMITTED count=1' "$work/preview.log")"
xdotool key --clearmodifiers space
wait_new_marker 'WEAVE_TEMPLATE_UNDO_COMMITTED count=1' "$undo_done_before"
test "$(app_state | without_template_prior)" = "$(printf '%s\n' "$before_undo" | without_template_prior)"
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42432\n') "$template_previous"
# A second cooperative fixture writer changes the post-delete snapshot
# after review. Confirmation must fail closed, preserving its exact bytes.
delete_review_before="$(grep -Fxc WEAVE_TEMPLATE_DELETE_REVIEW_OK "$work/preview.log")"
xdotool key --clearmodifiers alt+d
wait_new_marker WEAVE_TEMPLATE_DELETE_REVIEW_OK "$delete_review_before"
delete_count="$(grep -Fxc 'WEAVE_TEMPLATE_DELETE_OK count=0' "$work/preview.log")"
xdotool key --clearmodifiers space
wait_new_marker 'WEAVE_TEMPLATE_DELETE_OK count=0' "$delete_count"
undo_review_before="$(grep -Fxc WEAVE_TEMPLATE_UNDO_REVIEW "$work/preview.log")"
xdotool key --clearmodifiers alt+z
wait_new_marker WEAVE_TEMPLATE_UNDO_REVIEW "$undo_review_before"
(umask 077; printf 'WEAVE_LOCAL_TEMPLATES_V1\n42433\n' >"$template_dir/.r33-external")
mv -T -- "$template_dir/.r33-external" "$template_file"
outside_undo="$(app_state)"
xdotool key --clearmodifiers space
wait_marker 'WEAVE_TEMPLATE_UNDO_REJECTED Conflict'
test "$(app_state)" = "$outside_undo"
close_app
restart_app undo-restart
test "$(app_state)" = "$outside_undo"
xdotool key --clearmodifiers alt+m
wait_marker 'WEAVE_TEMPLATE_LIST_READY count=1'
sleep .3
xdotool key --clearmodifiers alt+z
sleep .3
if grep -Fxq WEAVE_TEMPLATE_UNDO_REVIEW "$work/preview.log"; then exit 1; fi
test "$(app_state)" = "$outside_undo"
close_app
echo WEAVE_TEMPLATE_UNDO_NATIVE_GREEN actual-review-cancel-delete-replace-undo stale-refused session-only no-auto-use
# Portable complete backup: new file, real native review and merge, no auto-use.
restart_app backup-start
xdotool key --clearmodifiers alt+m
wait_marker 'WEAVE_TEMPLATE_LIST_READY count=1'
sleep .3
manual_port 42434
xdotool key --clearmodifiers alt+r
wait_marker 'WEAVE_TEMPLATE_MANUAL_REVIEW create'
xdotool key --clearmodifiers space
wait_marker 'WEAVE_TEMPLATE_MANUAL_COMMITTED create'
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42433\n42434\n') "$template_file"
bundle="$HOME/weave-local-templates.txt"
test ! -e "$bundle"
before_bundle="$(app_state)"
open_bundle_export() {
  xdotool windowfocus "$window"
  xdotool key --clearmodifiers alt+shift+b
  bundle_dialog=''
  for _ in $(seq 1 100); do
    bundle_dialog="$(xdotool search --onlyvisible --name '^保存全部直连模板备份$' 2>/dev/null | head -n1 || true)"
    [[ -n "$bundle_dialog" ]] && break
    kill -0 "$pid" || return 1
    sleep .1
  done
  test -n "$bundle_dialog"
  xdotool windowfocus "$bundle_dialog";sleep .4
}
open_bundle_export
xdotool key --clearmodifiers Escape
wait_marker WEAVE_TEMPLATE_BACKUP_FILE_CANCELLED
test ! -e "$bundle"
test "$(app_state)" = "$before_bundle"
open_bundle_export
xdotool key --clearmodifiers Return
sleep .6
if xdotool search --onlyvisible --name '^保存全部直连模板备份$' 2>/dev/null | grep -Fxq "$bundle_dialog"; then
  xdotool windowfocus "$bundle_dialog";xdotool key --clearmodifiers Return
fi
wait_marker WEAVE_TEMPLATE_BACKUP_EXPORTED
test "$(stat -c %a "$bundle")" = 600
cmp "$template_file" "$bundle"
bundle_sha="$(sha256sum "$bundle")"
test "$(app_state)" = "$before_bundle"
# Explicit delete then merge only the missing port from portable backup.
xdotool windowfocus "$window";xdotool key --clearmodifiers alt+d
wait_marker WEAVE_TEMPLATE_DELETE_REVIEW_OK
xdotool key --clearmodifiers space
wait_marker 'WEAVE_TEMPLATE_DELETE_OK count=1'
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42434\n') "$template_file"
after_bundle_delete="$(app_state)"
select_backup() {
  local path="$1" marker="$2" previous chooser
  previous="$(grep -Fxc "$marker" "$work/preview.log" || true)"
  xdotool windowfocus "$window";xdotool key --clearmodifiers alt+shift+i
  chooser=''
  for _ in $(seq 1 100); do
    chooser="$(xdotool search --onlyvisible --name '^选择直连模板备份$' 2>/dev/null | head -n1 || true)"
    [[ -n "$chooser" ]] && break
    kill -0 "$pid" || return 1
    sleep .1
  done
  test -n "$chooser";xdotool windowfocus "$chooser";sleep .5
  xdotool key --clearmodifiers slash;sleep .2
  xdotool key --clearmodifiers ctrl+a
  printf '%s' "$path" | xclip -selection clipboard -in -quiet >/dev/null 2>&1 &
  clip_pid=$!;sleep .15;kill -0 "$clip_pid"
  xdotool key --clearmodifiers ctrl+v;sleep .25
  xdotool key --clearmodifiers Return;sleep .6
  if [[ "$(grep -Fxc "$marker" "$work/preview.log" || true)" == "$previous" ]] &&
     xdotool search --onlyvisible --name '^选择直连模板备份$' 2>/dev/null | grep -Fxq "$chooser"; then
    xdotool windowfocus "$chooser";xdotool key --clearmodifiers Return
  fi
  wait_new_marker "$marker" "$previous"
  kill "$clip_pid" 2>/dev/null || true;wait "$clip_pid" 2>/dev/null || true;clip_pid=''
  sleep .3
}
ready_marker=WEAVE_TEMPLATE_BACKUP_REVIEW_READY
mixed_marker='WEAVE_TEMPLATE_BACKUP_REVIEW added=1 existing=1'
select_backup "$bundle" "$mixed_marker"
wait_marker "$ready_marker"
test "$(app_state)" = "$after_bundle_delete"
xdotool key --clearmodifiers shift+Tab
xdotool key --clearmodifiers space
wait_marker WEAVE_TEMPLATE_BACKUP_REVIEW_CANCELLED
test "$(app_state)" = "$after_bundle_delete"
ready_count="$(grep -Fxc "$ready_marker" "$work/preview.log")"
select_backup "$bundle" "$mixed_marker"
wait_new_marker "$ready_marker" "$ready_count"
test "$(app_state)" = "$after_bundle_delete"
xdotool key --clearmodifiers space
wait_marker 'WEAVE_TEMPLATE_BACKUP_MERGED count=2'
test "$(app_state | without_template_prior)" = "$(printf '%s\n' "$before_bundle" | without_template_prior)"
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42434\n') "$template_previous"
after_bundle_merge="$(app_state)"
select_backup "$bundle" 'WEAVE_TEMPLATE_BACKUP_REVIEW added=0 existing=2'
test "$(app_state)" = "$after_bundle_merge"
bad_bundle="$HOME/bad-backup.txt"
printf 'WEAVE_LOCAL_TEMPLATES_V1\ncredential: BACKUP_TEST_ONLY\n' >"$bad_bundle"
select_backup "$bad_bundle" WEAVE_TEMPLATE_BACKUP_REVIEW_REFUSED
test "$(app_state)" = "$after_bundle_merge"
if grep -Fq BACKUP_TEST_ONLY "$work/preview.log" || grep -Fq "$bad_bundle" "$work/preview.log"; then exit 1; fi
# A stale reviewed merge may not overwrite an intervening list update.
delete_review_before="$(grep -Fxc WEAVE_TEMPLATE_DELETE_REVIEW_OK "$work/preview.log")"
xdotool windowfocus "$window";xdotool key --clearmodifiers alt+d
wait_new_marker WEAVE_TEMPLATE_DELETE_REVIEW_OK "$delete_review_before"
delete_count="$(grep -Fxc 'WEAVE_TEMPLATE_DELETE_OK count=1' "$work/preview.log")"
xdotool key --clearmodifiers space
wait_new_marker 'WEAVE_TEMPLATE_DELETE_OK count=1' "$delete_count"
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42434\n') "$template_file"
ready_count="$(grep -Fxc "$ready_marker" "$work/preview.log")"
select_backup "$bundle" "$mixed_marker"
wait_new_marker "$ready_marker" "$ready_count"
(umask 077; printf 'WEAVE_LOCAL_TEMPLATES_V1\n42434\n42435\n' >"$template_dir/.r34-external")
mv -T -- "$template_dir/.r34-external" "$template_file"
outside_backup="$(app_state)"
xdotool key --clearmodifiers space
wait_marker 'WEAVE_TEMPLATE_BACKUP_MERGE_REJECTED Conflict'
test "$(app_state)" = "$outside_backup"
test "$(sha256sum "$bundle")" = "$bundle_sha"
close_app
restart_app backup-restart
xdotool key --clearmodifiers alt+m
wait_marker 'WEAVE_TEMPLATE_LIST_READY count=2'
test "$(app_state)" = "$outside_backup"
test "$(sha256sum "$bundle")" = "$bundle_sha"
# R39: actual current saved-list mutation preserves a previous exact version.
# Remember the old selection first, then create a new port so the prior and
# remembered binding match. A recovered old list must never resurrect it.
sleep .3
xdotool key --clearmodifiers alt+u
wait_marker 'WEAVE_TEMPLATE_APPLY_OK port=42434'
navigate alt+1 home
xdotool key --clearmodifiers alt+y
wait_marker 'WEAVE_HOME_REMEMBER_COMMITTED port=42434 preview-only'
navigate alt+6 configuration
manual_port 42436
xdotool key --clearmodifiers alt+r
wait_marker 'WEAVE_TEMPLATE_MANUAL_REVIEW create'
xdotool key --clearmodifiers space
wait_marker 'WEAVE_TEMPLATE_MANUAL_COMMITTED create'
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42434\n42435\n42436\n') "$template_file"
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42434\n42435\n') "$template_previous"
close_app
# Controlled private fixture only; remove current to represent loss.
rm -- "$template_file"
restart_app recovery-missing
wait_marker 'WEAVE_HOME_REMEMBER_STALE no-restore'
xdotool key --clearmodifiers alt+m
wait_marker 'WEAVE_TEMPLATE_RECOVERY_AVAILABLE MissingCurrent'
test ! -e "$template_file"
recovery_before="$(app_state)"
xdotool key --clearmodifiers alt+shift+r
wait_marker 'WEAVE_TEMPLATE_RECOVERY_REVIEW count=2'
test "$(app_state)" = "$recovery_before"
xdotool key --clearmodifiers shift+Tab
xdotool key --clearmodifiers space
wait_marker WEAVE_TEMPLATE_RECOVERY_CANCELLED
test "$(app_state)" = "$recovery_before"
previous="$(grep -Fxc 'WEAVE_TEMPLATE_RECOVERY_REVIEW count=2' "$work/preview.log")"
xdotool key --clearmodifiers alt+shift+r
wait_new_marker 'WEAVE_TEMPLATE_RECOVERY_REVIEW count=2' "$previous"
(umask 077; printf 'WEAVE_LOCAL_TEMPLATES_V1\n42437\n' >"$template_dir/.r39-external")
mv -T -- "$template_dir/.r39-external" "$template_previous"
external_prior="$(app_state)"
xdotool key --clearmodifiers space
wait_marker 'WEAVE_TEMPLATE_RECOVERY_REJECTED Conflict'
test "$(app_state)" = "$external_prior"
test ! -e "$template_file"
(umask 077; printf 'WEAVE_LOCAL_TEMPLATES_V1\n42434\n42435\n' >"$template_dir/.r39-external")
mv -T -- "$template_dir/.r39-external" "$template_previous"
previous="$(grep -Fxc 'WEAVE_TEMPLATE_RECOVERY_REVIEW count=2' "$work/preview.log")"
xdotool key --clearmodifiers alt+shift+r
wait_new_marker 'WEAVE_TEMPLATE_RECOVERY_REVIEW count=2' "$previous"
xdotool key --clearmodifiers space
wait_marker 'WEAVE_TEMPLATE_RECOVERY_COMMITTED count=2'
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42434\n42435\n') "$template_file"
cmp "$template_file" "$template_previous"
cmp <(printf 'WEAVE_LOCAL_REMEMBERED_SELECTION_V1\n') "$remembered"
if grep -q '^WEAVE_HOME_REMEMBER_RESTORED ' "$work/preview.log"; then exit 1; fi
close_app
# Corrupt current recovery archives exact bounded fixture bytes privately.
(umask 077; printf 'broken synthetic template' >"$template_file")
restart_app recovery-corrupt
xdotool key --clearmodifiers alt+m
wait_marker 'WEAVE_TEMPLATE_RECOVERY_AVAILABLE Format'
xdotool key --clearmodifiers alt+shift+r
wait_marker 'WEAVE_TEMPLATE_RECOVERY_REVIEW count=2'
xdotool key --clearmodifiers space
wait_marker 'WEAVE_TEMPLATE_RECOVERY_COMMITTED count=2'
cmp "$template_previous" "$template_file"
mapfile -t corrupt_archives < <(find "$template_dir" -maxdepth 1 -type f -name 'templates.corrupt-*')
test "${#corrupt_archives[@]}" = 1
cmp <(printf 'broken synthetic template') "${corrupt_archives[0]}"
test "$(stat -c %a "${corrupt_archives[0]}")" = 600
close_app
restart_app recovery-restart template-remembered
wait_marker WEAVE_HOME_REMEMBER_ABSENT
xdotool key --clearmodifiers alt+j
sleep .2
if grep -q '^WEAVE_HOME_TEMPLATE_READY ' "$work/preview.log"; then exit 1; fi
cmp "$template_previous" "$template_file"
close_app
for log in "$work/recovery-missing-prior.log" "$work/recovery-corrupt-prior.log" "$work/recovery-restart-prior.log" "$work/preview.log"; do
  grep -E '^WEAVE_(TEMPLATE_RECOVERY_|HOME_REMEMBER_)' "$log" || true
done
echo WEAVE_TEMPLATE_RECOVERY_NATIVE_GREEN actual-prior missing-cancel stale-prior-refused exact-recovery remembered-forgotten corrupt-archived restart-no-auto-use
# R40: valid previous rollback after a real accidental-delete journey and
# normal app close/restart, not the damage-recovery path.
restart_app previous-equal
xdotool key --clearmodifiers alt+m
wait_marker 'WEAVE_TEMPLATE_LIST_READY count=2'
same_before="$(app_state)"
xdotool key --clearmodifiers alt+shift+r
wait_marker 'WEAVE_TEMPLATE_PREVIOUS_REFUSED NoPreviousChange'
test "$(app_state)" = "$same_before"
xdotool key --clearmodifiers alt+u
wait_marker 'WEAVE_TEMPLATE_APPLY_OK port=42434'
navigate alt+1 home
xdotool key --clearmodifiers alt+y
wait_marker 'WEAVE_HOME_REMEMBER_COMMITTED port=42434 preview-only'
navigate alt+6 configuration
xdotool key --clearmodifiers alt+d
wait_marker WEAVE_TEMPLATE_DELETE_REVIEW_OK
xdotool key --clearmodifiers space
wait_marker 'WEAVE_TEMPLATE_DELETE_OK count=1'
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42435\n') "$template_file"
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42434\n42435\n') "$template_previous"
close_app
restart_app previous-deleted
wait_marker 'WEAVE_HOME_REMEMBER_STALE no-restore'
xdotool key --clearmodifiers alt+m
wait_marker 'WEAVE_TEMPLATE_LIST_READY count=1'
previous_state="$(app_state)"
marker='WEAVE_TEMPLATE_PREVIOUS_REVIEW count=2 added=1 removed=0'
xdotool key --clearmodifiers alt+shift+r
wait_marker "$marker"
test "$(app_state)" = "$previous_state"
xdotool key --clearmodifiers shift+Tab
xdotool key --clearmodifiers space
wait_marker WEAVE_TEMPLATE_PREVIOUS_CANCELLED
test "$(app_state)" = "$previous_state"
previous="$(grep -Fxc "$marker" "$work/preview.log")"
xdotool key --clearmodifiers alt+shift+r
wait_new_marker "$marker" "$previous"
(umask 077; printf 'WEAVE_LOCAL_TEMPLATES_V1\n42436\n' >"$template_dir/.r40-external")
mv -T -- "$template_dir/.r40-external" "$template_file"
outside_previous="$(app_state)"
xdotool key --clearmodifiers space
wait_marker 'WEAVE_TEMPLATE_PREVIOUS_REJECTED Conflict'
test "$(app_state)" = "$outside_previous"
(umask 077; printf 'WEAVE_LOCAL_TEMPLATES_V1\n42435\n' >"$template_dir/.r40-external")
mv -T -- "$template_dir/.r40-external" "$template_file"
list_before="$(grep -Fxc 'WEAVE_TEMPLATE_LIST_READY count=1' "$work/preview.log")"
xdotool key --clearmodifiers alt+m
wait_new_marker 'WEAVE_TEMPLATE_LIST_READY count=1' "$list_before"
previous="$(grep -Fxc "$marker" "$work/preview.log")"
xdotool key --clearmodifiers alt+shift+r
wait_new_marker "$marker" "$previous"
xdotool key --clearmodifiers space
wait_marker 'WEAVE_TEMPLATE_PREVIOUS_COMMITTED count=2'
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42434\n42435\n') "$template_file"
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42435\n') "$template_previous"
cmp <(printf 'WEAVE_LOCAL_REMEMBERED_SELECTION_V1\n') "$remembered"
if grep -q '^WEAVE_HOME_REMEMBER_RESTORED ' "$work/preview.log"; then exit 1; fi
close_app
restart_app previous-restored template-remembered
wait_marker WEAVE_HOME_REMEMBER_ABSENT
xdotool key --clearmodifiers alt+j
sleep .2
if grep -q '^WEAVE_HOME_TEMPLATE_READY ' "$work/preview.log"; then exit 1; fi
navigate alt+6 configuration
xdotool key --clearmodifiers alt+m
wait_marker 'WEAVE_TEMPLATE_LIST_READY count=2'
xdotool key --clearmodifiers alt+shift+r
wait_marker 'WEAVE_TEMPLATE_PREVIOUS_REVIEW count=1 added=0 removed=1'
xdotool key --clearmodifiers space
wait_marker 'WEAVE_TEMPLATE_PREVIOUS_COMMITTED count=1'
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42435\n') "$template_file"
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42434\n42435\n') "$template_previous"
cmp <(printf 'WEAVE_LOCAL_REMEMBERED_SELECTION_V1\n') "$remembered"
close_app
for log in "$work/previous-equal-prior.log" "$work/previous-deleted-prior.log" "$work/previous-restored-prior.log" "$work/preview.log"; do
  grep -E '^WEAVE_(TEMPLATE_PREVIOUS_|HOME_REMEMBER_|TEMPLATE_RECOVERY_)' "$log" || true
done
echo WEAVE_TEMPLATE_PREVIOUS_NATIVE_GREEN actual-delete-restart review-diff cancel stale-refused restored reversible retained-prior forgotten no-auto-use
# Previously this remember writer closed even when an exact held lock refused
# the deferred write. Real native controlled same-turn close must retain the
# window/error and clear explicit Quit, then a successful retry exits.
env -u GSK_RENDERER WEAVE_UI_SMOKE=template-close-refusal "$binary" >"$work/template-deferred-close.log" 2>&1 &
pid=$!
for _ in $(seq 1 150); do
  if ! kill -0 "$pid" 2>/dev/null; then break; fi
  sleep .1
done
if kill -0 "$pid" 2>/dev/null; then cat "$work/template-deferred-close.log"; exit 1; fi
wait "$pid";pid=''
grep -Fxq 'WEAVE_TEMPLATE_DEFERRED_REMEMBER_REFUSAL_OK visible-error-exact-record-quit-cancelled' "$work/template-deferred-close.log"
grep -Fxq 'WEAVE_TEMPLATE_DEFERRED_REMEMBER_QUIT dispatched-pending-real-writer' "$work/template-deferred-close.log"
cmp <(printf 'WEAVE_LOCAL_REMEMBERED_SELECTION_V1\n42435\nWEAVE_LOCAL_TEMPLATES_V1\n42435\n') "$remembered"
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42435\n') "$template_file"
cmp <(printf 'WEAVE_LOCAL_TEMPLATES_V1\n42434\n42435\n') "$template_previous"
cat "$work/template-deferred-close.log"
echo WEAVE_TEMPLATE_DEFERRED_CLOSE_NATIVE_GREEN actual-refusal-kept-window-exact-record-explicit-quit-cleared-success-exit
echo WEAVE_TEMPLATE_BACKUP_NATIVE_GREEN actual-new-portable-file preview-cancel merge-missing-only duplicate-invalid-stale-refused restart-no-auto-use
echo 'WEAVE_TEMPLATE_EXPORT_ROUNDTRIP_NATIVE_GREEN explicit-local-save cancel no-overwrite exact-canonical-private-file reimport-save-restart-apply-delete'
echo 'WEAVE_TEMPLATE_MANUAL_NATIVE_GREEN actual-entry invalid-duplicate explicit-review-create-restart-apply replace-restart-apply-delete unchanged-v1'
test "$(label_state)" = "$label_before"
test "$(sha256sum "$valid" "$reordered" "$bad" "$large")" = "$input_before"
for log in "$work/preview.log" "$work/saved-prior.log" "$work/deleted-prior.log" "$work/manual-created-prior.log" "$work/manual-replaced-prior.log" "$work/exported-reimported-prior.log" "$work/remembered-first-prior.log" "$work/remembered-forgotten-prior.log" "${work}/remembered-stale-prior.log" "$work/undo-start-prior.log" "${work}/undo-restart-prior.log" "$work/backup-start-prior.log" "$work/backup-restart-prior.log"; do
  grep -E '^WEAVE_(TEMPLATE_|HOME_REMEMBER_|HOME_TEMPLATE_)' "$log"
done
echo 'WEAVE_TEMPLATE_NATIVE_GREEN verified-file explicit-save ordinary-close restart-list delete-review confirm-delete restart-empty unchanged-v1-and-input'
echo 'WEAVE_TEMPLATE_APPLY_NATIVE_GREEN saved-selection exact-typed-preview unchanged-private-state clear-on-delete no-connection'

# R46: ordinary list refresh must preserve the native selected target rather
# than switch to the applied/first port. A vanished choice stays unselected.
(umask 077; printf 'WEAVE_LOCAL_TEMPLATES_V1\n42435\n42436\n' >"$template_dir/.r46-external")
mv -T -- "$template_dir/.r46-external" "$template_file"
restart_app refresh-selection
xdotool key --clearmodifiers alt+m
wait_marker 'WEAVE_TEMPLATE_REFRESH_SELECTION selected=42435 apply=true delete=true export=true replace=false preflight=true'
sleep .3
xdotool key --clearmodifiers alt+u
wait_marker 'WEAVE_TEMPLATE_APPLY_OK port=42435'
refresh_before="$(app_state)"
first_refresh='WEAVE_TEMPLATE_REFRESH_SELECTION selected=42435 apply=true delete=true export=true replace=false preflight=true'
previous="$(grep -Fxc "$first_refresh" "$work/preview.log")"
xdotool key --clearmodifiers alt+m
wait_new_marker "$first_refresh" "$previous"
sleep .3
# reveal_manager focuses the actual native combo. Down moves from first to
# second; observe the Gtk changed signal before the next refresh.
xdotool key --clearmodifiers Down
wait_marker 'WEAVE_TEMPLATE_COMBO_SELECTION selected=42436'
test "$(app_state)" = "$refresh_before"
xdotool key --clearmodifiers alt+m
wait_marker 'WEAVE_TEMPLATE_REFRESH_SELECTION selected=42436 apply=true delete=true export=true replace=false preflight=true'
test "$(app_state)" = "$refresh_before"
sleep .3
xdotool key --clearmodifiers alt+u
wait_marker 'WEAVE_TEMPLATE_APPLY_OK port=42436'
test "$(app_state)" = "$refresh_before"
# Ensure replace is potentially available in this panel before losing target.
xdotool key --clearmodifiers alt+n
wait_marker WEAVE_TEMPLATE_MANUAL_ENTRY_FOCUSED
(umask 077; printf 'WEAVE_LOCAL_TEMPLATES_V1\n42435\n' >"$template_dir/.r46-external")
mv -T -- "$template_dir/.r46-external" "$template_file"
missing_before="$(app_state)"
xdotool key --clearmodifiers alt+m
missing='WEAVE_TEMPLATE_REFRESH_SELECTION selected=none apply=false delete=false export=false replace=false preflight=false'
wait_marker "$missing"
test "$(app_state)" = "$missing_before"
previous="$(grep -Fxc "$missing" "$work/preview.log")"
xdotool key --clearmodifiers alt+m
wait_new_marker "$missing" "$previous"
test "$(app_state)" = "$missing_before"
xdotool key --clearmodifiers alt+u
sleep .2
test "$(grep -Fxc 'WEAVE_TEMPLATE_APPLY_OK port=42435' "$work/preview.log")" = 1
test "$(grep -Fxc 'WEAVE_TEMPLATE_APPLY_OK port=42436' "$work/preview.log")" = 1
test "$(app_state)" = "$missing_before"
close_app
grep -E '^WEAVE_TEMPLATE_(REFRESH_SELECTION|COMBO_SELECTION|APPLY_OK)' "$work/preview.log"
echo 'WEAVE_TEMPLATE_REFRESH_SELECTION_NATIVE_GREEN actual-keyboard retained-unapplied-choice missing-remains-unselected dependent-actions-disabled no-writes-no-execution'
