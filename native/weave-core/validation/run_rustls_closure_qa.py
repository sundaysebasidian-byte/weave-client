"""Matched two-endpoint loopback QA, never a product or external destination."""
from pathlib import Path
import json
import os
import re
import subprocess
import tempfile
import time
from transport_tls_fixture import run_pwsh

BINARY = "weave-rustls-closure-qa.exe" if os.name == "nt" else "weave-rustls-closure-qa"
TIME = Path("/usr/bin/time")
PAIRS = (("plain", "inactive"), ("inactive", "plain"), ("plain", "inactive"), ("inactive", "plain"))


def test(variant, binary, directory, mode):
    if not binary.is_file():
        raise RuntimeError("locked fixture executable missing")
    env = {**os.environ, "WEAVE_RUSTLS_QA_DIRECTORY": str(directory), "WEAVE_RUSTLS_QA_MODE": mode}
    command = [str(binary)]
    measure = os.name != "nt" and TIME.is_file() and mode == "matched-plain"
    if measure:
        command = [str(TIME), "-f", "WEAVE_QA_MATCHED_PEAK_RSS_KIB %M", *command]
    started = time.perf_counter()
    receipt = subprocess.run(command, env=env, check=False, timeout=30,
                             capture_output=True, text=True)
    elapsed = time.perf_counter() - started
    print(receipt.stdout, end="", flush=True)
    if receipt.stderr:
        print(receipt.stderr, end="", flush=True)
    if receipt.returncode != 0:
        raise RuntimeError(f"owned fixture exit {receipt.returncode} mode={mode} variant={variant}")
    if mode in ("matched-plain", "matched-tls"):
        marker = f"WEAVE_OWNED_MATCHED_GREEN {'plain' if mode == 'matched-plain' else 'tls13'} bytes_each=65536"
        if receipt.stdout.splitlines().count(marker) != 1:
            raise RuntimeError("matched payload not proved")
        rss = None
        if measure:
            match = re.findall(r"(?m)^WEAVE_QA_MATCHED_PEAK_RSS_KIB (\d+)$", receipt.stderr)
            if len(match) != 1:
                raise RuntimeError("matched RSS receipt absent")
            rss = int(match[0])
        return {"variant": variant, "wall_s": elapsed, "peak_rss_kib": rss}
    if "WEAVE_RUSTLS_CLOSURE_GREEN cases=8" not in receipt.stdout or (
            "WEAVE_OWNED_TLS_LIFECYCLE_GREEN cases=4" not in receipt.stdout):
        raise RuntimeError("conformance receipt incomplete")
    return None


if __name__ == "__main__":
    binaries = {v: Path(os.environ[e]) / "release" / BINARY for v, e in
                (("plain", "WEAVE_QA_PLAIN_TARGET"), ("inactive", "WEAVE_QA_TLS_TARGET"))}
    with tempfile.TemporaryDirectory(prefix="weave-rustls-optional-qa-") as tmp:
        directory = Path(tmp)
        run_pwsh("[TransportTlsFixture]::WriteFixtures($env:WEAVE_TLS_DIRECTORY)",
                 {"WEAVE_TLS_DIRECTORY": str(directory)})
        for name in ("root.pem", "other.pem", "leaf.pem", "leaf.key"):
            file = directory / name
            if not file.is_file() or not 0 < file.stat().st_size <= 8192:
                raise RuntimeError("synthetic certificate size")
        for index, order in enumerate(PAIRS, 1):
            receipts = [test(v, binaries[v], directory, "matched-plain") for v in order]
            print("WEAVE_QA_INACTIVE_PAIR", json.dumps(
                {"pair": index, "order": order, "samples": receipts}, sort_keys=True), flush=True)
        test("active", binaries["inactive"], directory, "matched-tls")
        test("tls", binaries["inactive"], directory, "conformance")
    if directory.exists():
        raise RuntimeError("synthetic directory not removed")
    print("WEAVE_RUSTLS_INACTIVE_GREEN matched_pairs=4 active_control=1 conformance=12 cleanup", flush=True)
