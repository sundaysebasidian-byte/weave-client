#!/usr/bin/env bash
set -euo pipefail
work="$(mktemp -d "${TMPDIR:-/tmp}/weave-linux-smoke.XXXXXXXX")"
pid=''
cleanup(){ if [[ -n "$pid" ]]; then kill "$pid" 2>/dev/null||true;wait "$pid" 2>/dev/null||true;fi;rm -rf -- "$work"; }
trap cleanup EXIT
export GDK_BACKEND=x11 XDG_CONFIG_HOME="$work/config" WEAVE_SMOKE_ROOT="$work" WEAVE_UI_SMOKE=workspace-health
umask 077
printf '%s\n' WEAVE_LINUX_SYNTHETIC_TEST_ONLY >"$work/test-only"
mkdir -p "$XDG_CONFIG_HOME/weave-linux-prototype/catalog-data" "$XDG_CONFIG_HOME/weave-linux-prototype/template-data"
catalog="$XDG_CONFIG_HOME/weave-linux-prototype/catalog-data"
templates="$XDG_CONFIG_HOME/weave-linux-prototype/template-data"
printf 'WEAVE_LOCAL_CATALOG_V1\n1001\n1000\tSYNTHETIC_ONLY label\n' >"$catalog/catalog"
printf 'WEAVE_LOCAL_TEMPLATES_V1\n42431\n' >"$templates/templates"
printf 'WEAVE_LOCAL_REMEMBERED_SELECTION_V1\n42431\nWEAVE_LOCAL_TEMPLATES_V1\n42431\n' >"$templates/remembered-selection"
binary="$(realpath linux/ui/target/debug/weave-linux-desktop)"
"$binary" >"$work/ui.log" 2>&1 &pid=$!
wait_for(){
  local marker="$1" n="${2:-1}"
  for _ in $(seq 1 120);do
    if [[ "$(grep -Fc "$marker" "$work/ui.log" || true)" -ge "$n" ]];then return 0;fi
    if ! kill -0 "$pid" 2>/dev/null;then break;fi
    sleep .1
  done
  cat "$work/ui.log";return 1
}
wait_for 'WEAVE_UI_SMOKE_OK page=diagnostics'
wait_for 'WEAVE_WORKSPACE_HEALTH_NAV_GREEN catalog configuration remembered-home'
mapfile -t windows < <(xdotool search --onlyvisible --name '^Weave Linux$')
test "${#windows[@]}" = 1
window="${windows[0]}"
xdotool windowfocus "$window"
observe(){
  local expected="$1" before after
  before="$(find "$XDG_CONFIG_HOME" -type f -printf '%P\n' | sort;find "$XDG_CONFIG_HOME" -type f -print0|sort -z|xargs -0 -r sha256sum)"
  xdotool key --clearmodifiers alt+shift+h
  wait_for "WEAVE_WORKSPACE_HEALTH_RESULT $expected"
  after="$(find "$XDG_CONFIG_HOME" -type f -printf '%P\n' | sort;find "$XDG_CONFIG_HOME" -type f -print0|sort -z|xargs -0 -r sha256sum)"
  test "$before" = "$after"
}
observe 'Readable Readable Matching'
printf 'WEAVE_LOCAL_TEMPLATES_V1\n42432\n' >"$templates/templates"
observe 'Readable Readable Stale'
cp "$catalog/catalog" "$catalog/catalog.previous"
rm "$catalog/catalog"
printf 'synthetic invalid list' >"$templates/templates"
observe 'MissingWithPrior Damaged Unconfirmed'
printf 'WEAVE_LOCAL_TEMPLATES_V1\n42431\n' >"$templates/templates.previous"
rm "$templates/templates"
observe 'MissingWithPrior MissingWithPrior Unconfirmed'
# Existing valid current/record removed explicitly by synthetic harness.
rm "$catalog/catalog.previous" "$templates/templates.previous" "$templates/remembered-selection"
observe 'Empty Empty Absent'
# Unsafe catalog and template leaves must not be opened or changed.
printf 'sentinel' >"$work/untouched"
ln -s "$work/untouched" "$catalog/catalog"
ln -s "$work/untouched" "$templates/templates"
observe 'Unsafe Unsafe Absent'
test "$(cat "$work/untouched")" = sentinel
test -L "$catalog/catalog" && test -L "$templates/templates"
cat "$work/ui.log"
xdotool key --clearmodifiers ctrl+q
for _ in $(seq 1 100);do if ! kill -0 "$pid" 2>/dev/null;then break;fi;sleep .1;done
if kill -0 "$pid" 2>/dev/null;then exit 1;fi
wait "$pid";pid=''
echo WEAVE_WORKSPACE_HEALTH_NATIVE_GREEN real-keyboard-refresh navigation valid stale missing-prior damaged empty unsafe no-writes no-values
