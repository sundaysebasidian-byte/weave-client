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

# Run the separate reviewed-local-catalog acceptance in a fresh synthetic
# profile, through a real ordinary GTK process (never WEAVE_UI_SMOKE).
# Keep phase 1's exact current bytes outside the catalog directory while
# phase 2 admits only the explicitly reviewed previous version.
journey="$(mktemp -d "$work/catalog-actual-XXXXXXXX")"
mkdir -m 700 "$journey/home" "$journey/proof"
export HOME="$journey/home"
export XDG_CONFIG_HOME="$journey/config" XDG_CACHE_HOME="$journey/cache" XDG_DATA_HOME="$journey/data"
unset WEAVE_UI_SMOKE WEAVE_SMOKE_ROOT
binary="$(realpath linux/ui/target/debug/weave-linux-desktop)"
run_catalog_phase() {
  local phase="$1" window='' result=0 windows
  "$binary" >"$journey/$phase.app.log" 2>&1 &
  pid=$!
  for _ in $(seq 1 150); do
    windows="$(xdotool search --onlyvisible --name '^Weave Linux$' 2>/dev/null || true)"
    if [[ -n "$windows" && "$windows" != *$'\n'* ]] && [[ "$(xdotool getwindowpid "$windows" 2>/dev/null || true)" == "$pid" ]]; then
      window="$windows"
      break
    fi
    if ! kill -0 "$pid" 2>/dev/null; then break; fi
    sleep 0.1
  done
  test -n "$window"
  timeout 120s /usr/bin/python3 -B linux/ui/test-catalog-review-a11y.py "$window" "$journey" "$journey/proof" "$phase" || result=$?
  cat "$journey/$phase.app.log"
  test "$result" = 0
  /usr/bin/python3 -B - "$journey/proof/$phase-receipt.json" <<'PY'
import json, sys
with open(sys.argv[1], encoding="utf-8") as f:
    receipt = json.load(f)
assert receipt["actual"] is True and receipt["passed"] is True
assert receipt["rows"], "ordinary native catalog journey must have actual observations"
PY
  xdotool windowfocus "$window"
  xdotool key --clearmodifiers ctrl+q
  for _ in $(seq 1 100); do
    if ! kill -0 "$pid" 2>/dev/null; then wait "$pid"; pid=''; break; fi
    sleep 0.1
  done
  test -z "$pid"
  echo "WEAVE_CATALOG_REVIEW_NATIVE_CLOSE_OK $phase"
}

run_catalog_phase phase1
catalog="$XDG_CONFIG_HOME/weave-linux-prototype/catalog-data"
for leaf in catalog catalog.previous; do
  test -f "$catalog/$leaf" && test ! -L "$catalog/$leaf"
  test "$(stat -c %a "$catalog/$leaf")" = 600
done
prior="$(sha256sum "$catalog/catalog.previous" | cut -d' ' -f1)"
test ! -e "$journey/phase1-exact-current"
mv -- "$catalog/catalog" "$journey/phase1-exact-current"
test ! -e "$catalog/catalog"
test "$(sha256sum "$catalog/catalog.previous" | cut -d' ' -f1)" = "$prior"
run_catalog_phase phase2
test -f "$journey/phase1-exact-current"
test -f "$catalog/catalog" && test -f "$catalog/catalog.previous"
echo WEAVE_CATALOG_REVIEW_NATIVE_TWO_PHASES_OK
