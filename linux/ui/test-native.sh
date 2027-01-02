#!/usr/bin/env bash
set -euo pipefail

binary="$(realpath linux/ui/target/debug/weave-linux-desktop)"
work="$(mktemp -d "${TMPDIR:-/tmp}/weave-linux-smoke.XXXXXXXX")"
pid=''
close_work=''
restore_work=''
cleanup() {
  if [[ -n "$pid" ]]; then kill "$pid" 2>/dev/null || true; wait "$pid" 2>/dev/null || true; fi
  rm -rf -- "$work"
  if [[ -n "$close_work" ]]; then rm -rf -- "$close_work"; fi
  if [[ -n "$restore_work" ]]; then rm -rf -- "$restore_work"; fi
}
trap cleanup EXIT
export XDG_CONFIG_HOME="$work/config"
export GDK_BACKEND=x11
if WEAVE_UI_SMOKE=wide timeout 5s env -u WEAVE_SMOKE_ROOT "$binary"; then
  echo "must refuse smoke mode without an isolated test root" >&2
  exit 1
fi
test ! -e "$XDG_CONFIG_HOME"
export WEAVE_SMOKE_ROOT="$work"
(umask 077; printf '%s\n' 'WEAVE_LINUX_SYNTHETIC_TEST_ONLY' >"$work/test-only")
echo "WEAVE_SMOKE_ROOT_GUARD_OK"

for mode in wide narrow wide-cairo paper catalog catalog-narrow catalog-import diagnostics diagnostics-narrow diagnostics-clipboard diagnostics-invalid diagnostics-repair renderer-enable renderer-active; do
  renderer=()
  if [[ "$mode" == wide-cairo ]]; then renderer=(GSK_RENDERER=cairo); fi
  if [[ "$mode" == diagnostics ]]; then
    # This runner's synthetic configuration is reused between modes. Start
    # the field-intent witness from an explicit distinct ordinary UI state.
    prefs="$XDG_CONFIG_HOME/weave-linux-prototype/preferences"
    test -f "$prefs"
    printf 'dark=false\nreduced_motion=false\nlow_resource_renderer=false\n' >"$prefs"
    test "$(stat -c %a "$prefs")" = 600
  fi
  if [[ "$mode" == diagnostics-invalid || "$mode" == diagnostics-repair ]]; then
    prefs="$XDG_CONFIG_HOME/weave-linux-prototype/preferences"
    cp "$prefs" "$work/prior-preferences"
    printf '%s' 'broken synthetic preferences' >"$prefs"
  fi
  env -u GSK_RENDERER "${renderer[@]}" WEAVE_UI_SMOKE="$mode" "$binary" >"$work/$mode.log" 2>&1 &
  pid=$!
  ready=0
  for _ in $(seq 1 100); do
    if grep -Fq 'WEAVE_UI_SMOKE_OK' "$work/$mode.log"; then ready=1; break; fi
    if ! kill -0 "$pid" 2>/dev/null; then break; fi
    sleep 0.1
  done
  if [[ "$mode" == diagnostics-clipboard ]]; then
    clip_ready=0
    for _ in $(seq 1 100); do
      if grep -Fq 'WEAVE_DIAGNOSTIC_CLIPBOARD_CLEAR_OK' "$work/$mode.log"; then clip_ready=1; break; fi
      if ! kill -0 "$pid" 2>/dev/null; then break; fi
      sleep 0.1
    done
    test "$clip_ready" = 1
  fi
  cat "$work/$mode.log"
  test "$ready" = 1
  if [[ "$mode" == diagnostics-clipboard ]]; then
    kill "$pid"
    wait "$pid" 2>/dev/null || true
    pid=''
    continue
  fi
  if [[ "$mode" == wide ]]; then
    grep -Fxq 'WEAVE_CATALOG_DRAFT_RETENTION_OK lock-add lock-rename stale-add refresh successful-add' "$work/$mode.log"
  fi
  if [[ "$mode" == diagnostics-repair ]]; then grep -Fq 'WEAVE_DIAGNOSTIC_PREFERENCES_REPAIR_OK' "$work/$mode.log"; fi
  if [[ "$mode" == diagnostics ]]; then grep -Fq 'WEAVE_PREFERENCE_FIELD_INTENT_OK' "$work/$mode.log"; fi
  if [[ "$mode" == diagnostics-invalid || "$mode" == diagnostics-repair ]]; then grep -Fq 'WEAVE_DIAGNOSTIC_INVALID_PREFERENCES_OK' "$work/$mode.log"; fi
  if [[ "$mode" == diagnostics || "$mode" == diagnostics-narrow ]]; then grep -Fq 'WEAVE_DIAGNOSTIC_REPORT_OK display=X11' "$work/$mode.log"; fi
  if [[ "$mode" == renderer-active ]]; then grep -Fq "WEAVE_RENDERER_PREFERENCE_ACTIVE actual=GskCairoRenderer" "$work/$mode.log"; fi
  mapfile -t windows < <(xdotool search --onlyvisible --name '^Weave Linux$')
  test "${#windows[@]}" = 1
  window="${windows[0]}"
  sleep 0.4
  import -window "$window" "$work/$mode.png"
  dimensions="$(identify -format '%wx%h' "$work/$mode.png")"
  echo "WEAVE_NATIVE_SCREEN $mode $dimensions"
  if [[ "$mode" == narrow || "$mode" == catalog-narrow || "$mode" == catalog-import || "$mode" == renderer-enable || "$mode" == diagnostics-narrow ]]; then test "$dimensions" = 720x600; else test "$dimensions" = 1120x760; fi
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
  if [[ "$mode" == wide ]]; then
    xdotool windowfocus "$window"
    previous="$(grep -c '^WEAVE_NATIVE_NAV diagnostics$' "$work/$mode.log" || true)"
    xdotool key --clearmodifiers alt+5
    sleep 0.35
    current="$(grep -c '^WEAVE_NATIVE_NAV diagnostics$' "$work/$mode.log" || true)"
    test "$current" -gt "$previous"
    echo "WEAVE_NATIVE_DIAGNOSTIC_KEYBOARD_OK Alt+5"
    previous="$(grep -c '^WEAVE_NATIVE_NAV settings$' "$work/$mode.log" || true)"
    xdotool key --clearmodifiers alt+3
    sleep 0.35
    current="$(grep -c '^WEAVE_NATIVE_NAV settings$' "$work/$mode.log" || true)"
    test "$current" -gt "$previous"
    previous="$(grep -c '^WEAVE_NATIVE_NAV home$' "$work/$mode.log" || true)"
    xdotool mousemove --window "$window" 75 137 click 1
    sleep 0.35
    current="$(grep -c '^WEAVE_NATIVE_NAV home$' "$work/$mode.log" || true)"
    test "$current" -gt "$previous"
    echo "WEAVE_NATIVE_OS_INPUT_OK keyboard=Alt+3 pointer=home"
  fi
  kill "$pid"
  wait "$pid" 2>/dev/null || true
  pid=''
  if [[ "$mode" == wide ]]; then
    catalog="$XDG_CONFIG_HOME/weave-linux-prototype/catalog-data/catalog"
    test -f "$catalog"
    printf '%s' 'broken synthetic fixture' >"$catalog"
  elif [[ "$mode" == diagnostics-repair ]]; then
    mapfile -t archived < <(find "$(dirname "$prefs")" -maxdepth 1 -type f -name 'preferences.corrupt-*')
    test "${#archived[@]}" = 1
    test "$(cat "${archived[0]}")" = 'broken synthetic preferences'
    test "$(stat -c %a "${archived[0]}")" = 600
    cp "$work/prior-preferences" "$prefs"
  elif [[ "$mode" == diagnostics-invalid ]]; then
    test "$(cat "$prefs")" = 'broken synthetic preferences'
    cp "$work/prior-preferences" "$prefs"
  elif [[ "$mode" == narrow ]]; then
    test "$(find "$XDG_CONFIG_HOME/weave-linux-prototype/catalog-data" -maxdepth 1 -type f -name 'catalog.corrupt-*' | wc -l)" -eq 1
  fi
done

# A separate pristine synthetic root proves that a real normal close during
# the pending GTK commit retains the selected durable save before final exit.
close_work="$(mktemp -d "${TMPDIR:-/tmp}/weave-linux-smoke.XXXXXXXX")"
(umask 077; printf '%s\n' 'WEAVE_LINUX_SYNTHETIC_TEST_ONLY' >"$close_work/test-only")
env -u GSK_RENDERER XDG_CONFIG_HOME="$close_work/config" WEAVE_SMOKE_ROOT="$close_work" \
  WEAVE_UI_SMOKE=catalog-pending-close timeout 15s "$binary" >"$close_work/close.log" 2>&1
cat "$close_work/close.log"
grep -Fxq 'WEAVE_CATALOG_CLOSE_REFUSAL_OK retained-window-draft-no-files' "$close_work/close.log"
grep -Fxq 'WEAVE_CATALOG_PENDING_CLOSE_DEFERRED actual-gtk-close-during-durable-worker' "$close_work/close.log"
catalog="$close_work/config/weave-linux-prototype/catalog-data/catalog"
cmp <(printf 'WEAVE_LOCAL_CATALOG_V1\n1001\n1000\t关闭前保存\n') "$catalog"
cmp <(printf 'WEAVE_LOCAL_CATALOG_V1\n1000\n') "$catalog.previous"
test "$(stat -c %a "$catalog")" = 600
test "$(stat -c %a "$catalog.previous")" = 600
echo WEAVE_CATALOG_PENDING_CLOSE_NATIVE_GREEN exact-current-exact-previous-private-clean-exit


# Both reviewed durable restore paths must use the ordinary close guard.
# The worker actually refuses a held writer lock first, then completes a
# newly reviewed confirmation. Post-exit bytes distinguish valid history
# (allocator high-water unchanged) from exact corrupt-recovery archival.
for kind in history recovery; do
  restore_work="$(mktemp -d "${TMPDIR:-/tmp}/weave-linux-smoke.XXXXXXXX")"
  (umask 077; printf '%s\n' 'WEAVE_LINUX_SYNTHETIC_TEST_ONLY' >"$restore_work/test-only")
  env -u GSK_RENDERER XDG_CONFIG_HOME="$restore_work/config" WEAVE_SMOKE_ROOT="$restore_work" \
    WEAVE_UI_SMOKE="catalog-$kind-close" timeout 20s "$binary" >"$restore_work/restore.log" 2>&1
  cat "$restore_work/restore.log"
  grep -Fxq "WEAVE_CATALOG_RESTORE_CLOSE_REFUSAL_OK $kind visible exact-current-prior no-archive quit-cleared" "$restore_work/restore.log"
  grep -Fxq "WEAVE_CATALOG_RESTORE_CLOSE_DEFERRED $kind actual-durable-worker" "$restore_work/restore.log"
  catalog="$restore_work/config/weave-linux-prototype/catalog-data/catalog"
  if [[ "$kind" == history ]]; then
    cmp <(printf 'WEAVE_LOCAL_CATALOG_V1\n1002\n1000\t恢复基线\n') "$catalog"
    cmp <(printf 'WEAVE_LOCAL_CATALOG_V1\n1002\n1000\t恢复基线\n1001\t恢复新增\n') "$catalog.previous"
    test "$(find "$(dirname "$catalog")" -maxdepth 1 -type f -name 'catalog.corrupt-*' | wc -l)" -eq 0
  else
    cmp <(printf 'WEAVE_LOCAL_CATALOG_V1\n1001\n1000\t恢复基线\n') "$catalog"
    cmp "$catalog" "$catalog.previous"
    mapfile -t archived < <(find "$(dirname "$catalog")" -maxdepth 1 -type f -name 'catalog.corrupt-*')
    test "${#archived[@]}" -eq 1
    cmp <(printf '%s' 'broken synthetic recovery fixture') "${archived[0]}"
    test "$(stat -c %a "${archived[0]}")" = 600
  fi
  test "$(stat -c %a "$catalog")" = 600
  test "$(stat -c %a "$catalog.previous")" = 600
  echo "WEAVE_CATALOG_RESTORE_PENDING_CLOSE_NATIVE_GREEN $kind exact-state clean-exit"
  rm -rf -- "$restore_work"
  restore_work=''
done
