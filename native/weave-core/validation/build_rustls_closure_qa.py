"""Measure exact locked QA package build, not the product core."""
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import time
import tomllib

PACKAGE = Path(__file__).resolve().parent / "rustls-closure-qa"


def archives():
    cache = Path(os.environ.get("CARGO_HOME", Path.home() / ".cargo")) / "registry" / "cache"
    lock = tomllib.loads((PACKAGE / "Cargo.lock").read_text(encoding="utf-8"))
    total = 0
    present = 0
    packages = [p for p in lock["package"] if p.get("source") == "registry+https://github.com/rust-lang/crates.io-index"]
    for item in packages:
        name = f'{item["name"]}-{item["version"]}.crate'
        matches = [p for p in cache.glob(f"*/{name}") if p.is_file()]
        if not matches:
            continue
        found = False
        for path in matches:
            with path.open("rb") as stream:
                digest = hashlib.file_digest(stream, "sha256").hexdigest()
            if digest != item["checksum"]:
                raise RuntimeError("registry archive digest mismatch")
            found = True
        if found:
            present += 1
            total += matches[0].stat().st_size
    print("WEAVE_RUSTLS_REGISTRY_ARCHIVES", json.dumps(
        {"registry_packages": len(packages), "cached_verified": present, "compressed_bytes": total},
        sort_keys=True), flush=True)


if __name__ == "__main__":
    archives()
    started = time.perf_counter()
    subprocess.run(["cargo", "build", "--release", "--offline", "--locked"],
                   cwd=PACKAGE, check=True, timeout=300)
    elapsed = time.perf_counter() - started
    binary = Path(os.environ["CARGO_TARGET_DIR"]) / "release" / (
        "weave-rustls-closure-qa.exe" if os.name == "nt" else "weave-rustls-closure-qa")
    if not binary.is_file():
        raise RuntimeError("locked fixture release binary absent")
    print("WEAVE_RUSTLS_BUILD_MEASURE", json.dumps(
        {"platform": sys.platform, "release_wall_seconds": elapsed, "fixture_binary_bytes": binary.stat().st_size},
        sort_keys=True), flush=True)
