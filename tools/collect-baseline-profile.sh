#!/usr/bin/env bash
# Refreshes app/src/main/baseline-prof.txt from a debug build on an emulator with root access.
# Usage: tools/collect-baseline-profile.sh <emulator serial> [package]
# Start the app a few times first and walk through the paths that the profile should cover.
set -euo pipefail
serial=${1:?emulator serial}
package=${2:-io.weave.client.next.acceptance}
case $serial in emulator-*) ;; *) echo "Only emulators are supported" >&2; exit 2 ;; esac
target="$(cd "$(dirname "$0")/.." && pwd)/app/src/main/baseline-prof.txt"
dump=$(mktemp)
trap 'rm -f "$dump"' EXIT
adb -s "$serial" shell cmd package dump-profiles --dump-classes-and-methods "$package"
adb -s "$serial" exec-out su 0 cat "/data/misc/profman/$package-primary.prof.txt" > "$dump"
python3 - "$dump" "$target" <<'PY'
import collections, re, sys
source, target = sys.argv[1:]
methods = collections.defaultdict(list)
for line in open(source):
    # Startup methods of the app and its YAML reader. Synthetic names change with every build.
    found = re.match(r"([HSP]*S[HSP]*)(L(?:io/weave|org/yaml)/[\w$/\-]+;)(->\S+)$", line.strip())
    if found and "ExternalSynthetic" not in line:
        methods[found[2]].append((found[1], found[3]))
rows = []
for name in sorted(methods):
    rows.append(name)
    if len(methods[name]) > 12:
        rows += sorted(flags + name + method for flags, method in methods[name])
    else:
        flags = "".join(flag for flag in "HSP" if any(flag in used for used, _ in methods[name]))
        rows.append(flags + name + "->**(**)**")
if len(rows) < 500:
    sys.exit("The profile is too small; use the app first")
with open(target, "w") as out:
    out.write("# Classes and methods used from a cold start to a protected connection and a first look at every tab.\n")
    out.write("# Collected with tools/collect-baseline-profile.sh; Compose and coroutines bring their own profiles.\n")
    out.write("\n".join(rows) + "\n")
print(f"{len(rows)} rules")
PY
