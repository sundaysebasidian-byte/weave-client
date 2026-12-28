#!/usr/bin/env python3
"""Verify every pinned storage instrumentation method was started and passed once."""
import collections
import pathlib
import re
import sys

IDENTITY = re.compile(r"[A-Za-z0-9_.$]+#[A-Za-z0-9_$]+")
EXPECTED_COUNT = 173


def verify(roster_text: str, result_text: str) -> None:
    names = roster_text.splitlines()
    if (len(names) != EXPECTED_COUNT or len(set(names)) != EXPECTED_COUNT
            or any(not IDENTITY.fullmatch(name) for name in names)):
        raise ValueError("Invalid pinned storage test roster")
    expected = set(names)
    started = collections.Counter()
    passed = collections.Counter()
    test_class = test_method = None
    for line in result_text.splitlines():
        if line.startswith("INSTRUMENTATION_STATUS: class="):
            if test_class is not None:
                raise ValueError("Duplicate instrumentation class field")
            test_class = line.split("=", 1)[1]
        elif line.startswith("INSTRUMENTATION_STATUS: test="):
            if test_method is not None:
                raise ValueError("Duplicate instrumentation method field")
            test_method = line.split("=", 1)[1]
        elif line.startswith("INSTRUMENTATION_STATUS_CODE:"):
            if test_class is None or test_method is None:
                raise ValueError("Instrumentation status without complete test identity")
            identity = f"{test_class}#{test_method}"
            code = line.split(":", 1)[1].strip()
            if identity not in expected:
                raise ValueError(f"Unexpected storage test: {identity}")
            if code == "1":
                started[identity] += 1
                if started[identity] != 1:
                    raise ValueError(f"Repeated storage test start: {identity}")
            elif code == "0":
                if started[identity] != 1:
                    raise ValueError(f"Storage test passed without a start: {identity}")
                passed[identity] += 1
                if passed[identity] != 1:
                    raise ValueError(f"Repeated storage test pass: {identity}")
            else:
                raise ValueError(f"Unsuccessful storage test: {identity}, code {code}")
            test_class = test_method = None
    if test_class is not None or test_method is not None:
        raise ValueError("Incomplete final storage test identity")
    if set(started) != expected or set(passed) != expected:
        raise ValueError(f"Missing starts: {sorted(expected - set(started))}; missing passes: {sorted(expected - set(passed))}")
    if f"OK ({EXPECTED_COUNT} tests)" not in result_text.splitlines():
        raise ValueError("Storage success summary missing")


if __name__ == "__main__":
    try:
        roster, result = map(pathlib.Path, sys.argv[1:])
        verify(roster.read_text(encoding="utf-8"), result.read_text(encoding="utf-8"))
    except (OSError, ValueError) as error:
        raise SystemExit(str(error))
    print(f"Storage exact identities: {EXPECTED_COUNT} started once, passed once, zero unexpected or unsuccessful")
