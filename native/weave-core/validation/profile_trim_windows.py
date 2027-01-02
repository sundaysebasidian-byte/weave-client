"""Paired current Rust explicit trim/no-op profile, no reference download."""
import os
from pathlib import Path
import platform
import subprocess
import tempfile

if platform.system() != "Windows":
    raise RuntimeError("Windows owned fixture only")
target = Path("target/release").resolve(strict=True) / "examples"
with tempfile.TemporaryDirectory(prefix="weave-owned-trim-profile-") as scratch:
    env = os.environ.copy()
    env["WEAVE_CORE_PROFILE_COMPARE"] = "1"
    subprocess.run([
        target / "compare.exe", "--trim-profile",
        target / "profile_trim_child.exe", Path(scratch) / "data",
    ], env=env, check=True, timeout=240)
