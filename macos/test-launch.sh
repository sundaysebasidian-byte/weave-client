#!/bin/bash
# Opens a packaged Weave.app on a CI runner and fails if it does not stay up. It runs twice,
# so the second start reads whatever the first one saved.
set -euo pipefail
[[ "${GITHUB_ACTIONS:-}" == true ]] || { echo 'Disposable CI runner only'; exit 64; }
app="${1:?usage: test-launch.sh PATH/Weave.app [EVIDENCE_DIRECTORY]}"
evidence="${2:-$(mktemp -d)}"
reports="$HOME/Library/Logs/DiagnosticReports"
mkdir -p "$evidence"

# Reuse the two already built, non-production packages in the existing
# integrity job. Never run this fixture in the production release job.
lightweight_status=0
if [[ "${GITHUB_WORKFLOW:-}" == "macOS integrity" ]]; then
  macos_root="$(cd "$(dirname "$0")" && pwd)"
  previews=("$macos_root"/build/package.*/Weave.app)
  [[ "${#previews[@]}" == 1 && -d "${previews[0]}" ]] || { echo 'Expected one prior preview'; exit 1; }
  # Deterministic harness regressions run without any native interactions.
  python3 -B "$macos_root/Tools/LightweightQA/test_journey_diagnostics.py"
  python3 "$macos_root/Tools/LightweightQA/journey.py" "${previews[0]}" "$app" "$evidence/lightweight" || lightweight_status=$?
  if [[ "$lightweight_status" != 0 ]]; then
    # Preserve the two original smoke rounds only if the real isolated
    # fixture cleanup was established. The lightweight gate stays failed.
    python3 - "$evidence/lightweight/journey.json" <<'PY_CHECK'
import json, sys
from pathlib import Path
r = json.loads(Path(sys.argv[1]).read_text())["cleanup"]
assert set(r) == {"ownedProcessRetired","preferencesRestored","keychainRestored",
                  "fixtureFilesRetired","proxyBaselineUnchanged"} and all(v is True for v in r.values())
PY_CHECK
  fi
  # Separate same-host performance observation. The existing launch and
  # lightweight functional gates above/below remain mandatory. A missing
  # measurement is HOLD, not a claimed optimization; resume smoke only after
  # exact disposable fixture retirement (or no mutation during preflight).
  if [[ "$lightweight_status" == 0 ]]; then
    host_status=0
    python3 -B "$macos_root/Tools/LightweightQA/test_main_host.py"
    python3 -B "$macos_root/Tools/LightweightQA/test_memory_regions.py"
    python3 -B "$macos_root/Tools/LightweightQA/test_connected_main_host.py"
    # One matched, controlled-connected supplemental tour, not another
    # offline timing repeat. Existing original lightweight and smoke gates
    # remain mandatory. Local relay only; no public test destination.
    python3 -B "$macos_root/Tools/LightweightQA/connected-main-host.py" "$app" "$evidence/main-host-connected" || host_status=$?
    python3 - "$evidence/main-host-connected/terminal.json" <<'PY_HOST'
import json, sys
from pathlib import Path
r = json.loads(Path(sys.argv[1]).read_text())
assert r["fixtureCleanupExact"] is True
assert r["appOnly"] is True and r["coreMemoryIncluded"] is False and r["noExternalRelay"] is True
if r["actualConnectedComparisonComplete"] is not True:
    print("HOLD: controlled connected main-host comparison incomplete; no measured improvement claimed")
PY_HOST
    if [[ "$host_status" != 0 ]]; then
      echo "HOLD: separate controlled connected main-host observation exit $host_status"
    fi
    # Only proven pre-launch reversibility HOLD and exact fixture cleanup
    # admit the offline fallback. Never continue after uncertain network state.
    if python3 - "$evidence/main-host-connected/terminal.json" <<'PY_FALLBACK'
import json, sys
from pathlib import Path
r=json.loads(Path(sys.argv[1]).read_text())
sys.exit(0 if r.get("offlineFallbackEligible") is True and r.get("connectionAttempted") is False
         and r.get("fixtureCleanupExact") is True and r.get("actualConnectedComparisonComplete") is False else 1)
PY_FALLBACK
    then
      offline_status=0
      python3 -B "$macos_root/Tools/LightweightQA/main-host.py" "$app" "$evidence/main-host" || offline_status=$?
      python3 - "$evidence/main-host/terminal.json" <<'PY_OFFLINE'
import json, sys
from pathlib import Path
r=json.loads(Path(sys.argv[1]).read_text())
assert r["safeToContinue"] is True and r["fixture"] == "offline-150-node-main-app-only"
if r["actualComparisonComplete"] is not True:
    print("HOLD: offline fallback comparison incomplete")
PY_OFFLINE
      if [[ "$offline_status" != 0 ]]; then
        echo "HOLD: separate offline main-host observation exit $offline_status"
      fi
    fi
  fi
fi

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
exit "$lightweight_status"
