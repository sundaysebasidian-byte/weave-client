#!/bin/bash
# Opens a packaged Weave.app on a CI runner and fails if it does not stay up. It runs twice,
# so the second start reads whatever the first one saved.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true ]] || { echo 'Disposable CI runner only'; exit 64; }
app="${1:?usage: test-launch.sh PATH/Weave.app [EVIDENCE_DIRECTORY]}"
evidence="${2:-$(mktemp -d)}"
reports="$HOME/Library/Logs/DiagnosticReports"
mkdir -p "$evidence"

for round in first second; do
  open -n --stdout "$evidence/$round.out" --stderr "$evidence/$round.err" "$app"
  sleep 25
  pid="$(pgrep -n -f "$app/Contents/MacOS/WeaveMac" || true)"
  if [[ -z "$pid" ]]; then
    echo "Weave did not stay open on the $round start" >&2
    cat "$evidence/$round.err" >&2 || true
    sleep 10
    for report in "$reports"/WeaveMac*; do
      [[ -f "$report" ]] && { cp "$report" "$evidence/"; cat "$report" >&2; }
    done
    exit 1
  fi
  screencapture -x "$evidence/$round.png" || true
  kill "$pid"
  for _ in {1..20}; do kill -0 "$pid" 2>/dev/null || break; sleep 0.5; done
  kill -9 "$pid" 2>/dev/null || true
done
echo 'Weave opened and stayed open twice'
