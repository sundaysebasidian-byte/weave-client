"""Use the official hash-pinned RustSec binary on this QA lock only."""
import hashlib
import io
import os
from pathlib import Path
import subprocess
import tarfile
import tempfile

EXPECTED = "b77993532b253fcbf550996d7716465ec3d734d4e74e7f87bfb65a19add0fb59"
SIZE = 6407948
URL = ("https://github.com/rustsec/rustsec/releases/download/cargo-audit/v0.23.0/"
       "cargo-audit-x86_64-unknown-linux-gnu-v0.23.0.tgz")
ROOT = Path(__file__).resolve().parent / "rustls-closure-qa"

if __name__ == "__main__":
    lock = ROOT / "Cargo.lock"
    if not lock.is_file():
        raise RuntimeError("reviewed QA lock absent")
    original = lock.read_bytes()
    with tempfile.TemporaryDirectory(prefix="weave-qa-audit-") as tmp:
        directory = Path(tmp)
        archive = directory / "audit.tgz"
        subprocess.run(["curl", "--fail", "--location", "--silent", "--show-error",
                        "--proto", "=https", "--max-time", "60", "--max-filesize", str(SIZE),
                        "--output", str(archive), URL], check=True, timeout=70)
        contents = archive.read_bytes()
        if len(contents) != SIZE or hashlib.sha256(contents).hexdigest() != EXPECTED:
            raise RuntimeError("official audit release digest mismatch")
        with tarfile.open(fileobj=io.BytesIO(contents), mode="r:gz") as tar:
            entries = [m for m in tar.getmembers()
                       if m.isfile() and Path(m.name).name == "cargo-audit"]
            if len(entries) != 1 or not 0 < entries[0].size <= 32 * 1024 * 1024:
                raise RuntimeError("unexpected audit executable")
            binary = directory / "cargo-audit"
            with tar.extractfile(entries[0]) as source:
                binary.write_bytes(source.read())
            binary.chmod(0o700)
        print("WEAVE_RUSTLS_AUDIT_BINARY_SHA256_GREEN", flush=True)
        env = {**os.environ, "PATH": str(directory) + os.pathsep + os.environ["PATH"],
               "CARGO_HOME": str(directory / "cargo-home")}
        subprocess.run(["cargo", "audit", "--version"], env=env, cwd=directory, check=True, timeout=10)
        subprocess.run(["cargo", "audit", "--file", str(lock), "--json"],
                       env=env, cwd=directory, check=True, timeout=120)
    if lock.read_bytes() != original or directory.exists():
        raise RuntimeError("audit changed lock or temp cleanup failed")
    print("WEAVE_RUSTLS_AUDIT_GREEN exact-lock read-only", flush=True)
