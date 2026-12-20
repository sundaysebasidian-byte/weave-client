#!/usr/bin/env bash
set -euo pipefail

# Remove only generated local release and emulator state. Source, Git metadata,
# signing custody, and published artifacts are deliberately outside this list.
root_dir="$(cd "$(dirname "$0")/.." && pwd)"
workspace_dir="$(cd "$root_dir/.." && pwd)"

python3 - "$root_dir" "$workspace_dir" <<'PY'
from pathlib import Path
import shutil
import sys

root = Path(sys.argv[1])
workspace = Path(sys.argv[2])
generated_dirs = (
    root / "app" / "build",
    root / ".gradle",
    root / ".kotlin",
    workspace / "release",
    workspace / "avd",
)
generated_files = (
    workspace / "avd.log",
    workspace / "review.log",
    workspace / "timer.log",
    workspace / "timer.txt",
)
for path in generated_dirs:
    if path.is_dir():
        shutil.rmtree(path)
for path in generated_files:
    path.unlink(missing_ok=True)
for path in workspace.glob("build*.log"):
    path.unlink(missing_ok=True)
print("Local generated artifacts removed.")
PY
