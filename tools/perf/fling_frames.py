"""Summarize one window's Android gfxinfo framestats, without assuming 60 or 120 Hz."""
import csv
import json
import math
import sys

NS_PER_MS = 1_000_000
MISSING = 2**63 - 1


def positive(row, key):
    try:
        value = int(row.get(key, ""))
        return value if 0 < value < MISSING else None
    except (TypeError, ValueError):
        return None


def summarize(lines):
    rows = csv.DictReader(lines)
    required = {"Flags", "IntendedVsync", "FrameCompleted"}
    if not required.issubset(rows.fieldnames or ()):
        return None
    elapsed = []
    late = 0
    budgeted = 0
    intervals = []
    rejected = 0
    for row in rows:
        start = positive(row, "IntendedVsync")
        end = positive(row, "FrameCompleted")
        if row.get("Flags") != "0" or not start or not end or end <= start:
            rejected += 1
            continue
        elapsed.append((end - start) / NS_PER_MS)
        deadline = positive(row, "FrameDeadline")
        if deadline and deadline > start:
            budgeted += 1
            late += end > deadline
        interval = positive(row, "FrameInterval")
        if interval:
            intervals.append(interval)
    elapsed.sort()

    def percentile(p):
        return round(elapsed[math.ceil(len(elapsed) * p) - 1], 3) if elapsed else None

    return {
        "frames": len(elapsed), "discarded": rejected,
        "p50_ms": percentile(0.5), "p95_ms": percentile(0.95),
        "frames_with_deadline": budgeted, "past_deadline": late if budgeted else None,
        "frames_with_interval": len(intervals),
        "near_120hz_budget": sum(7_900_000 <= ns <= 8_800_000 for ns in intervals) if intervals else None,
    }


def report(source):
    sections = []
    block = None
    for raw in source:
        line = raw.strip()
        if line == "---PROFILEDATA---":
            if block is None:
                block = []
            else:
                result = summarize(block)
                if result is not None:
                    sections.append(result)
                block = None
        elif block is not None and line:
            block.append(line)
    return sections


if __name__ == "__main__":
    result = report(sys.stdin)
    print(json.dumps(result, indent=2))
    sys.exit(0 if any(section["frames"] for section in result) else 2)
