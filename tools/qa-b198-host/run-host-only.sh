#!/usr/bin/env bash
# PREP only. This guard does not authorize creating any GitHub branch or workflow run.
set -euo pipefail
S=${1:?exact clean source checkout required}
O=${2:?new task-owned receipt directory required}
Q="$(cd "$(dirname "$0")" && pwd)"
MODE="${3:-run}"
[[ "$MODE" == preflight || "$MODE" == run ]]
M="$Q/profiles-bound-with-ci.json"
: "${WEAVE_B198_SOURCE_SHA:?exact independently authorized source commit required}"
: "${WEAVE_B198_SOURCE_PARENT:?exact independently authorized source parent required}"
: "${WEAVE_B198_CONTROL_SHA:?exact independently authorized controller commit required}"
: "${WEAVE_B198_EXPECTED_REF:?exact independently authorized branch required}"
: "${WEAVE_B198_CONTROL_TREE:?exact independently authorized controller tree required}"
[[ "${GITHUB_REPOSITORY:-}" == sundaysebasidian-byte/weave-client && "${GITHUB_REPOSITORY_ID:-}" == 1335945585 && "${GITHUB_REPOSITORY_OWNER_ID:-}" == 292981763 ]]
[[ "${GITHUB_EVENT_NAME:-}" == create && "${GITHUB_RUN_ATTEMPT:-}" == 1 ]]
[[ "${GITHUB_SHA:-}" == "$WEAVE_B198_CONTROL_SHA" && "${GITHUB_REF:-}" == "$WEAVE_B198_EXPECTED_REF" ]]
[[ "$WEAVE_B198_EXPECTED_REF" == refs/heads/qa/b198-* ]]
python3 -B - "${GITHUB_EVENT_PATH:?actual event required}" "$WEAVE_B198_EXPECTED_REF" <<'PY_BIND'
import json,sys
e=json.load(open(sys.argv[1]))
if e.get("ref_type")!="branch" or e.get("ref")!=sys.argv[2].removeprefix("refs/heads/"):
    raise SystemExit("B198_CREATE_EVENT_BINDING_HOLD")
PY_BIND
[[ "$(git -C "$Q" rev-parse HEAD)" == "$WEAVE_B198_CONTROL_SHA" ]]
[[ "$(git -C "$Q" rev-parse HEAD^{tree})" == "$WEAVE_B198_CONTROL_TREE" ]]
commit_parent() {
  git -C "$1" cat-file commit HEAD | python3 -c 'import re,sys; h=sys.stdin.buffer.read().split(b"\n\n",1)[0]; p=[line[7:] for line in h.splitlines() if line.startswith(b"parent ")]; assert len(p)==1 and re.fullmatch(b"[0-9a-f]{40}",p[0]); print(p[0].decode())'
}
# Raw commit object's header exposes the real parent even in a depth-1 checkout.
[[ "$(commit_parent "$Q")" == "$WEAVE_B198_SOURCE_SHA" ]]
[[ "$(git -C "$S" rev-parse HEAD)" == "$WEAVE_B198_SOURCE_SHA" ]]
[[ "$(commit_parent "$S")" == "$WEAVE_B198_SOURCE_PARENT" ]]
[[ "$(git -C "$S" rev-parse HEAD^{tree})" == d5bc77046dc7642cd08c5ef53412327558daf3e4 ]]
[[ -z "$(git -C "$S" status --porcelain)" ]]
[[ ! -e "$S/app/build" && ! -L "$S/app/build" ]]
python3 -B "$Q/verify_source_roster.py" "$S" "$M"
python3 -B "$Q/verify_native_storage_source.py" "$S" "$Q/native-storage-source-roster.jsonl"
python3 -B "$S/tools/test-android-storage-roster.py"
if [[ "$MODE" == preflight ]]; then
  printf "B198_APPROVED_SCOPED_PREFLIGHT source=%s tree=%s parent=%s control=%s tree=%s\n" "$WEAVE_B198_SOURCE_SHA" "$(git -C "$S" rev-parse HEAD^{tree})" "$WEAVE_B198_SOURCE_PARENT" "$WEAVE_B198_CONTROL_SHA" "$WEAVE_B198_CONTROL_TREE"
  exit 0
fi
python3 -B "$Q/capture_profiles.py" prepare --root "$S" --out "$O" --manifest "$M"     --source-sha "$WEAVE_B198_SOURCE_SHA" --source-parent "$WEAVE_B198_SOURCE_PARENT" --control-sha "$WEAVE_B198_CONTROL_SHA" --control-tree "$WEAVE_B198_CONTROL_TREE" --run "${GITHUB_RUN_ID:?actual run required}"
mapfile -t CLASSES < <(PYTHONPATH="$Q" python3 -B - "$M" <<'PY'
import sys,read_profiles
m=read_profiles.load(__import__('pathlib').Path(sys.argv[1]))
for c in m["profiles"]+m["parityClasses"]:print(c["class"])
PY
)
[[ ${#CLASSES[@]} == 104 ]]
FILTERS=()
for klass in "${CLASSES[@]}"; do FILTERS+=(--tests "$klass"); done
set +e
(cd "$S" && ./gradlew --no-daemon --no-configuration-cache --no-parallel --max-workers=1 --console=plain     --init-script "$Q/init.gradle" :app:testDebugUnitTest --rerun "${FILTERS[@]}") 2>&1 | tee "$O/task.log"
status=( "${PIPESTATUS[@]}" )
set -e
[[ ${#status[@]} == 2 ]]
if [[ ${status[1]} != 0 ]]; then exit "${status[1]}"; fi
python3 -B "$Q/capture_profiles.py" capture --root "$S" --out "$O" --manifest "$M"     --source-sha "$WEAVE_B198_SOURCE_SHA" --source-parent "$WEAVE_B198_SOURCE_PARENT" --control-sha "$WEAVE_B198_CONTROL_SHA" --control-tree "$WEAVE_B198_CONTROL_TREE" --run "$GITHUB_RUN_ID" --exit "${status[0]}"
[[ ${status[0]} == 0 ]]
python3 -B "$Q/read_profiles.py" "$O/raw" "$M" "$O/task.log" "$O/result.json" --capture "$O/capture.json"
# Raw capture, strict summary and held scopes are independent evidence only.
