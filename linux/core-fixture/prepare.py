#!/usr/bin/env python3
"""Prepare only the explicitly fixed upstream Linux artifact for an isolated test."""
import gzip
import hashlib
import json
from pathlib import Path
import platform
import shutil
import subprocess
import sys

MAX_BINARY_BYTES = 96 * 1024 * 1024
HERE = Path(__file__).resolve().parent
VERSION = "v1.19.35"

def main():
    if len(sys.argv) != 2:
        raise SystemExit("Pass an empty, dedicated CI output directory.")
    output = Path(sys.argv[1])
    if not output.is_absolute() or output.is_symlink() or not output.is_dir() or any(output.iterdir()):
        raise SystemExit("Refusing a nonempty or unsuitable output directory.")
    lock = json.loads((HERE / "upstream-lock.json").read_text())
    if lock["version"] != VERSION:
        raise SystemExit("Unexpected version in upstream lock.")
    arch = platform.machine()
    if arch not in ("x86_64", "aarch64"):
        raise SystemExit("Unsupported fixture architecture.")
    asset = lock["archives"][arch]
    expected_name = {
        "x86_64": "mihomo-linux-amd64-v1-v1.19.35.gz",
        "aarch64": "mihomo-linux-arm64-v1.19.35.gz",
    }[arch]
    if asset["name"] != expected_name:
        raise SystemExit("Unexpected archive name.")
    archive = output / expected_name
    url = f"https://github.com/MetaCubeX/mihomo/releases/download/{VERSION}/{expected_name}"
    subprocess.run([
        "curl", "--fail", "--location", "--silent", "--show-error",
        "--proto", "=https", "--proto-redir", "=https",
        "--max-redirs", "4", "--connect-timeout", "15", "--max-time", "180",
        "--retry", "1", "--output", str(archive), url,
    ], check=True)
    if archive.stat().st_size != asset["size"]:
        raise SystemExit("Pinned archive size mismatch.")
    archive_hasher = hashlib.sha256()
    with archive.open("rb") as file:
        for chunk in iter(lambda: file.read(1024 * 1024), b""):
            archive_hasher.update(chunk)
    archive_digest = archive_hasher.hexdigest()
    if archive_digest != asset["sha256"]:
        raise SystemExit("Pinned archive digest mismatch.")
    binary = output / "mihomo"
    digest = hashlib.sha256()
    count = 0
    with gzip.open(archive, "rb") as source, binary.open("xb") as destination:
        while chunk := source.read(1024 * 1024):
            count += len(chunk)
            if count > MAX_BINARY_BYTES:
                raise SystemExit("Extracted artifact exceeds size limit.")
            digest.update(chunk)
            destination.write(chunk)
    with binary.open("rb") as file:
        if file.read(4) != b"\x7fELF":
            raise SystemExit("Extracted file is not an ELF binary.")
    if count != asset["binary_size"] or digest.hexdigest() != asset["binary_sha256"]:
        raise SystemExit("Pinned extracted binary size or digest mismatch.")
    binary.chmod(0o755)
    shutil.copyfile(HERE / "isolated_test.py", output / "isolated_test.py")
    print(f"WEAVE_CORE_ARCHIVE_OK arch={arch} bytes={asset['size']} sha256={archive_digest}")
    print(f"WEAVE_CORE_BINARY_OK arch={arch} bytes={count} sha256={digest.hexdigest()}")
    # The archive isn't used inside the test container.
    archive.unlink()

if __name__ == "__main__":
    main()
