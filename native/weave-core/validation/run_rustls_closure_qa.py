"""Run only the owned synthetic no-socket Rustls closure fixture."""
from pathlib import Path
import os
import subprocess
import tempfile
from transport_tls_fixture import run_pwsh


if __name__ == "__main__":
    target = Path(os.environ["CARGO_TARGET_DIR"])
    binary = target / "release" / ("weave-rustls-closure-qa.exe" if os.name == "nt" else "weave-rustls-closure-qa")
    if not binary.is_file():
        raise RuntimeError("locked fixture executable missing")
    with tempfile.TemporaryDirectory(prefix="weave-rustls-closure-qa-") as tmp:
        directory = Path(tmp)
        run_pwsh("[TransportTlsFixture]::WriteFixtures($env:WEAVE_TLS_DIRECTORY)",
                 {"WEAVE_TLS_DIRECTORY": str(directory)})
        for name in ("root.pem", "other.pem", "leaf.pem", "leaf.key"):
            path = directory / name
            if not path.is_file() or not 0 < path.stat().st_size <= 8192:
                raise RuntimeError("synthetic fixture size")
        command = [str(binary)]
        if os.name != "nt" and Path("/usr/bin/time").is_file():
            command = ["/usr/bin/time", "-f", "WEAVE_RUSTLS_FIXTURE_PEAK_RSS_KIB %M", *command]
        subprocess.run(command, env={
            **os.environ, "WEAVE_RUSTLS_QA_DIRECTORY": str(directory)
        }, check=True, timeout=20)
    if directory.exists():
        raise RuntimeError("synthetic directory not removed")
    print("WEAVE_RUSTLS_CLEANUP_GREEN", flush=True)
