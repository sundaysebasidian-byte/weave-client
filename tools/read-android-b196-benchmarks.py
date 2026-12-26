#!/usr/bin/env python3
"""Read actual Build 196 JUnit measurements; never substitute timings or infer UI speed."""
import ast
import pathlib
import re
import sys
import xml.etree.ElementTree as ET

SUITES = {
    "io.weave.client.ui.Android196ProjectionBenchmarkTest": (
        {"repeatedNodeMetricSort", "retainedLogSearch", "repeatedConnectionAppSort"},
        {"4096 node latency sort", "1000 retained log rows / 20 polls",
         "4096 connections / 64 app labels", "4096 connections / owned close IDs"},
    ),
    "io.weave.client.core.diagnostics.Android196EvidenceBenchmarkTest": (
        {"boundedSmallEvidenceRead", "distinctAppOwnersByObservedHost", "mergeForegroundTrafficArchive"},
        {"1200 B evidence / 512 KiB cap", "500 requests / 31 observed hosts",
         "3600 retained traffic rows / 120 counters"},
    ),
    "io.weave.client.transfer.Android196DigestBenchmarkTest": (
        {"canonicalBackupDigest"}, {"2048 entry digest"},
    ),
    "io.weave.client.core.control.Android196AlertBenchmarkTest": (
        {"idleNotificationPollNoShownNodes"}, {"4096 idle alert rows"},
    ),
    "io.weave.client.routing.Android196RuleBenchmarkTest": (
        {"largeCommentHeavyRulePayload"}, {"comment-heavy rule candidate"},
    ),
}
pattern = re.compile(r"^BUILD196 (.+) prior/current median ns = \[(\d+), (\d+)\]$")
control_pattern = re.compile(r"^BUILD196-CONTROL (.+) prior/current (median ns|allocated bytes) = \[(\d+), (\d+)\]$")
SAMPLE_LABEL = "1000 retained log rows / 20 polls"
SAMPLE_SUITE = "io.weave.client.ui.Android196ProjectionBenchmarkTest"
sample_pattern = re.compile(r"^BUILD196-SAMPLES (.+) (median ns|allocated bytes) prior=(\[[0-9, ]+\]) current=(\[[0-9, ]+\])$")
EXPECTED_CONTROLS = {
    "io.weave.client.ui.Android196ProjectionBenchmarkTest": {
        ("4096 connections / owned close IDs", "allocated bytes"),
        (SAMPLE_LABEL, "allocated bytes"),
    },
    "io.weave.client.routing.Android196RuleBenchmarkTest": {
        ("comment-heavy rule candidate", "allocated bytes"),
        ("10000 normal rule rows", "median ns"),
        ("10000 normal rule rows", "allocated bytes"),
    },
}
root = pathlib.Path(sys.argv[1])
paths = {path.name: path for path in root.glob("TEST-*Android196*BenchmarkTest.xml")}
if paths.keys() != {f"TEST-{name}.xml" for name in SUITES}:
    raise SystemExit("Build 196 benchmark XML suite roster mismatch")
measurements = {}
controls = {}
samples = {}
for suite_name, (expected_cases, expected_labels) in SUITES.items():
    path = paths[f"TEST-{suite_name}.xml"]
    suite = ET.parse(path).getroot()
    if suite.tag != "testsuite" or suite.get("name") != suite_name:
        raise SystemExit(f"Incorrect suite identity: {path.name}")
    if suite.get("tests") != str(len(expected_cases)) or any(
        suite.get(field) != "0" for field in ("failures", "errors", "skipped")
    ):
        raise SystemExit(f"Nonpassing or incomplete benchmark suite: {path.name}")
    cases = suite.findall("testcase")
    if len(cases) != len(expected_cases) or {case.get("name") for case in cases} != expected_cases:
        raise SystemExit(f"Incorrect testcase roster: {path.name}")
    if any(case.get("classname") != suite_name or any(
        case.find(tag) is not None for tag in ("failure", "error", "skipped")
    ) for case in cases):
        raise SystemExit(f"Incorrect testcase outcome or identity: {path.name}")
    labels = set()
    local_controls = set()
    expected_controls = EXPECTED_CONTROLS.get(suite_name, set())
    for node in suite.iter("system-out"):
        for line in (node.text or "").splitlines():
            match = pattern.fullmatch(line.strip())
            if not match:
                sample = sample_pattern.fullmatch(line.strip())
                if line.strip().startswith("BUILD196-SAMPLES"):
                    if not sample:
                        raise SystemExit("Malformed benchmark sample roster")
                    name, unit, prior, current = sample.groups()
                    key = name, unit
                    if suite_name != SAMPLE_SUITE or name != SAMPLE_LABEL or key in samples:
                        raise SystemExit(f"Unexpected or duplicate benchmark samples: {key}")
                    lhs, rhs = ast.literal_eval(prior), ast.literal_eval(current)
                    if any(len(values) != 40 or any(
                        type(value) is not int or value < 0 or (unit == "median ns" and value == 0)
                        for value in values
                    ) for values in (lhs, rhs)):
                        raise SystemExit(f"Incorrect benchmark sample count or value: {key}")
                    samples[key] = lhs, rhs
                    continue
                control = control_pattern.fullmatch(line.strip())
                if control:
                    name, unit, prior, current = control.groups()
                    key = name, unit
                    if key not in expected_controls or key in controls:
                        raise SystemExit(f"Unexpected or duplicate benchmark control: {key}")
                    prior, current = int(prior), int(current)
                    if unit == "median ns" and (prior <= 0 or current <= 0):
                        raise SystemExit(f"Invalid control timing: {name}")
                    local_controls.add(key)
                    controls[key] = prior, current
                continue
            name, prior, current = match.groups()
            if name not in expected_labels or name in measurements:
                raise SystemExit(f"Unexpected or duplicate benchmark: {name}")
            prior, current = int(prior), int(current)
            if prior <= 0 or current <= 0:
                raise SystemExit(f"Invalid timing: {name}")
            labels.add(name)
            measurements[name] = prior, current
    if labels != expected_labels:
        raise SystemExit(f"Missing benchmark measurements: {sorted(expected_labels - labels)}")
    if local_controls != expected_controls:
        raise SystemExit(f"Missing benchmark controls: {sorted(expected_controls - local_controls)}")
if samples.keys() != {(SAMPLE_LABEL, "median ns"), (SAMPLE_LABEL, "allocated bytes")}:
    raise SystemExit("Missing retained-log timing or allocation samples")
for (name, unit), (prior, current) in sorted(samples.items()):
    expected = measurements[name] if unit == "median ns" else controls[name, unit]
    if (sorted(prior)[20], sorted(current)[20]) != expected:
        raise SystemExit(f"Benchmark samples do not reproduce medians: {name} {unit}")
    wins = sum(a > b for a, b in zip(prior, current))
    ties = sum(a == b for a, b in zip(prior, current))
    print(f"BUILD196-SAMPLES {name} {unit}: current lower in {wins}/40 paired measurements; equal in {ties}/40")
for (name, unit), (prior, current) in sorted(controls.items()):
    print(f"BUILD196-CONTROL {name}: prior={prior} {unit}, current={current} {unit}")
for name, (prior, current) in sorted(measurements.items()):
    print(f"BUILD196 {name}: prior={prior} ns, current={current} ns, ratio={prior/current:.4f}x")
print(f"BUILD196 suites={len(SUITES)}; passing testcases={sum(len(cases) for cases, _ in SUITES.values())}; measured pairs={len(measurements)}; faster={sum(a > b for a,b in measurements.values())}; no device-wide speed claim")
