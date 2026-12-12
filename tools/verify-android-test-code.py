#!/usr/bin/env python3
"""Prepare verification artifacts before instrumentation on an opted-in emulator."""
import json
import os
from pathlib import Path
import subprocess
import sys


def verify(adb, port, serial, results, product_id, test_id):
    if os.environ.get("WEAVE_ISOLATED_EMULATOR") != "1" or not serial.startswith("emulator-"):
        raise ValueError("Code verification requires an explicitly disposable emulator")
    packages = ("io.weave.client", "io.weave.client.next")
    if os.environ.get("WEAVE_ISOLATED_BACKUP_FIXTURE") == "1":
        packages = ("io.weave.client.next.acceptance",)
    if product_id not in packages or test_id != product_id + ".test":
        raise ValueError("Unexpected debug/test APK identities")
    results.mkdir(parents=True, exist_ok=True)
    status = {}
    # Cold verification finished just after five minutes on the hosted x86 guest.
    # Keep the same verifier and strict Success receipt, with a bounded hosted margin.
    timeout = 360 if os.environ.get("WEAVE_HOSTED_SLOW_TIMING") == "1" else 300
    for package in (product_id, test_id):
        path = results / (package + "-verification.txt")
        args = [adb, "-P", str(port), "-s", serial, "shell", "cmd", "package", "compile", "-m", "verify", "-f", package]
        with path.open("w") as log:
            try:
                result = subprocess.run(args, stdout=log, stderr=subprocess.STDOUT, text=True, timeout=timeout)
                status[package] = {"exit_code": result.returncode}
            except subprocess.TimeoutExpired:
                status[package] = {"error": "timeout", "timeout_seconds": timeout}
        success = status[package].get("exit_code") == 0 and "Success" in path.read_text().splitlines()
        status[package]["verified"] = success
        (results / "code-verification.json").write_text(json.dumps(status, indent=2) + "\n")
        if not success:
            return False
    return True


if __name__ == "__main__":
    adb, port, serial, results, product_id, test_id = sys.argv[1:]
    if not verify(adb, int(port), serial, Path(results), product_id, test_id):
        sys.exit("APK code verification failed; instrumentation was not started")
