#!/usr/bin/env python3
"""Index history without equating a co-edited test, keyword, or passing suite with bug coverage."""
import argparse
import csv
import json
import re
import subprocess
from pathlib import Path

def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("revision")
    ap.add_argument("releases", type=Path, help="Unmodified GitHub releases API JSON array, matching the chosen baseline")
    ap.add_argument("out", type=Path)
    args = ap.parse_args()
    args.out.mkdir(exist_ok=True, parents=True)

    def write(name, columns, records):
        with (args.out / name).open("w", encoding="utf-8", newline="") as f:
            w = csv.writer(f, delimiter="\t", lineterminator="\n")
            w.writerow(columns)
            w.writerows(records)
    def history(*opts):
        rows = subprocess.check_output(["git", "log", *opts, "--format=%H%x09%s", args.revision, "--", "app/src/main", "native/qr-luma/kernel.rs", "native/subscription-envelope/src/lib.rs"]).decode().splitlines()
        return [row.split("\t", 1) for row in rows]
    write("android-history.tsv", ["kind", "commit", "subject"], [
        *[("nonmerge", sha, title) for sha, title in history("--no-merges")],
        *[("integration-first-parent", sha, title) for sha, title in history("--merges", "--first-parent")],
    ])
    # A release may have Fixes in two languages. Prefer the Chinese/mixed section. Keep
    # narrative releases in the inventory; scan their bodies explicitly before counting all bugs.
    releases = []; items = []; narrative = []
    for release in json.loads(args.releases.read_text(encoding="utf-8")):
        tag = release["tag_name"]
        if tag.startswith(("windows-", "macos-", "ios-", "linux-", "harmony-")) or release["draft"]:
            continue
        sections = []; current = ("", [])
        for line in (release["body"] or "").splitlines():
            m = re.match(r"^#{1,6}\s+(.+?)\s*$", line)
            if m:
                sections.append(current); current = (m[1], [])
            else:
                current[1].append(line)
        sections.append(current)
        fixes = [s for s in sections if re.search(r"(?:\bfix(?:es)?\b|修复)", s[0], re.I)]
        chosen = next((s for s in fixes if "修复" in s[0]), fixes[0] if fixes else None)
        n = 0
        if chosen:
            for line in chosen[1]:
                m = re.match(r"^\s*(?:[-*]|\d+[.)、])\s+(.+?)\s*$", line)
                if m:
                    n += 1; items.append((tag, n, m[1]))
        if not chosen:
            for title, lines in sections:
                # Collect all substantive, human-readable bullets, not just language-specific
                # "fix" keywords. The manual queue includes improvements, mixed claims and known
                # issues as well as genuine fixes; it is intentionally NOT a defect count.
                for line in lines:
                    m = re.match(r"^\s*(?:[-*]|\d+[.)、])\s+(.+?)\s*$", line)
                    if m:
                        narrative.append((tag, title or "(introduction)", m[1]))
        releases.append((tag, release["html_url"], n, "explicit section" if n else "manual narrative/notes review required"))
    write("android-releases.tsv", ["release","source","explicit_fix_rows","coverage_scope"], releases)
    write("android-release-fixes.tsv", ["release","source_row","reported_defects (split compound rows in review)"], items)
    write("android-release-narratives.tsv", ["release","source_section","reported_bullet (not necessarily a fix)"], narrative)
    print(f"{len(releases)} releases, {len(items)} explicitly labeled fix rows; neither equals the number of bugs.")

if __name__ == "__main__":
    main()
