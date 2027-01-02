"""Explicit Windows-only paired baseline using the existing pinned comparator.
All benchmark data flows only on the existing owned loopback fixtures.
No previous/worker sweeps, no user config or system networking changes.
"""
import os
from pathlib import Path
import platform
import subprocess
import tempfile
from compare import fetch


def main():
    if platform.system() != "Windows":
        raise RuntimeError("Windows profile only")
    target = Path("target/release").resolve(strict=True)
    with tempfile.TemporaryDirectory(prefix="weave-core-profile-") as scratch:
        directory = Path(scratch)
        # Same existing official pinned release archive and digest guard.
        reference = fetch(directory, "Windows")
        env = os.environ.copy()
        env["WEAVE_CORE_PROFILE_COMPARE"] = "1"
        subprocess.run([
            target / "examples/compare.exe",
            "--profile",
            target / "weave-core.exe",
            reference,
            directory / "data",
        ], check=True, timeout=240, env=env)


if __name__ == "__main__":
    main()
