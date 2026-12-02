#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
d=$(mktemp -d)
trap 'rm -rf "$d"' EXIT
java validation/JvmReference.java > "$d/jvm"
cargo run --quiet --release --example verify > "$d/native"
python3 - "$d" <<'PY'
import sys,pathlib
p=pathlib.Path(sys.argv[1])
expected=set((p/'jvm').read_text().splitlines())
seen=set()
fallback=0
for line in (p/'native').read_text().splitlines():
    key,state=line.split()
    assert key not in seen
    seen.add(key)
    if state=='?': fallback+=1
    else: assert (key in expected)==(state=='1'), (key,state)
assert len(seen)==2048*14 and expected<=seen
print(f'{len(seen)} decisions, {len(seen)-fallback} exact native decisions, {fallback} explicitly deferred to JVM; no mismatch')
PY
