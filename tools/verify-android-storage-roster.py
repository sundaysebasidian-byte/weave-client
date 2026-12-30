#!/usr/bin/env python3
"""Verify that every instrumentation method the roster names for a phase started and passed once."""
import collections
import pathlib
import re
import sys

IDENTITY = re.compile(r"[A-Za-z0-9_.$]+#[A-Za-z0-9_$]+")
ROSTER = pathlib.Path(__file__).with_name("android-arm-full-phase-roster.txt")


def phase_names(roster_text: str, phase: str) -> list[str]:
    return [name for row, name in (line.split("|", 1) for line in roster_text.splitlines()) if row == phase]


def verify(names: list[str], result_text: str) -> None:
    if not names or len(set(names)) != len(names) or any(not IDENTITY.fullmatch(name) for name in names):
        raise ValueError("Invalid test roster")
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
                raise ValueError(f"Unexpected test: {identity}")
            if code == "1":
                started[identity] += 1
                if started[identity] != 1:
                    raise ValueError(f"Repeated test start: {identity}")
            elif code == "0":
                if started[identity] != 1:
                    raise ValueError(f"Test passed without a start: {identity}")
                passed[identity] += 1
                if passed[identity] != 1:
                    raise ValueError(f"Repeated test pass: {identity}")
            else:
                raise ValueError(f"Unsuccessful test: {identity}, code {code}")
            test_class = test_method = None
    if test_class is not None or test_method is not None:
        raise ValueError("Incomplete final test identity")
    if set(started) != expected or set(passed) != expected:
        raise ValueError(f"Missing starts: {sorted(expected - set(started))}; missing passes: {sorted(expected - set(passed))}")
    if f"OK ({len(names)} tests)" not in result_text.splitlines():
        raise ValueError("Success summary missing")


if __name__ == "__main__":
    phase, result = sys.argv[1:]
    try:
        names = phase_names(ROSTER.read_text(encoding="utf-8"), phase)
        verify(names, pathlib.Path(result).read_text(encoding="utf-8", errors="replace"))
    except (OSError, ValueError) as error:
        raise SystemExit(f"{phase}: {error}")
    print(f"{phase}: all {len(names)} tests passed")
