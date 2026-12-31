#!/usr/bin/env python3
"""Rebuilds the Mac app's built-in policy lists (macos/Resources/policies/lists.txt).

Usage: python3 tools/build-mac-policy-lists.py <checkout of v2fly/domain-list-community> <its commit> <YYYY-MM-DD>
Patterns the core's domain sets cannot hold (regexp, keyword) are left out. `cn` keeps only what the
bundled GeoSite.dat does not already cover. Note the commit in docs/GEODATA_PROVENANCE.md.
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
GEOSITE = ROOT / "app/src/main/assets/geodata/GeoSite.dat"
TARGET = ROOT / "macos/Resources/policies/lists.txt"
data, commit, date = Path(sys.argv[1]) / "data", sys.argv[2], sys.argv[3]
assert re.fullmatch(r"[0-9a-f]{40}", commit) and re.fullmatch(r"\d{4}-\d{2}-\d{2}", date)
NAME = re.compile(r"(?:[a-z0-9_](?:[a-z0-9_-]{0,61}[a-z0-9_])?\.)*[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")


def load(name):
    """The (kind, value, attributes) entries of one source file with its includes."""
    entries = []
    for line in (data / name).read_text().splitlines():
        parts = line.split("#")[0].split()
        if not parts:
            continue
        flags = {part[1:] for part in parts[1:] if part.startswith("@")}
        kind, _, value = parts[0].rpartition(":")
        if kind == "include":
            for entry in load(value):
                if all(flag[1:] not in entry[2] if flag.startswith("-") else flag in entry[2] for flag in flags):
                    entries.append(entry)
        else:
            entries.append((kind or "domain", value.lower(), flags))
    return entries


def bundled(category):
    """The (type, value) entries of one category of GeoSite.dat: 2 is a suffix, 3 a full name."""
    def fields(blob):
        position = 0

        def number():
            nonlocal position
            value = shift = 0
            while True:
                byte = blob[position]
                position += 1
                value |= (byte & 127) << shift
                shift += 7
                if byte < 128:
                    return value
        while position < len(blob):
            key = number()
            if key & 7 == 0:
                yield key >> 3, number()
            else:
                assert key & 7 == 2
                size = number()
                position += size
                yield key >> 3, blob[position - size:position]

    for _, site in fields(GEOSITE.read_bytes()):
        parts = list(fields(site))
        if (1, category.encode()) in parts:
            for key, domain in parts:
                if key == 2:
                    values = dict(fields(domain))
                    yield values.get(1, 0), values[2].decode()


def covered(name, suffixes):
    labels = name.split(".")
    return any(".".join(labels[index:]) in suffixes for index in range(len(labels)))


def section(name, known=frozenset()):
    entries = [(kind, value) for kind, value, flags in load(name) if kind in ("domain", "full") and "!cn" not in flags]
    assert all(NAME.fullmatch(value) for _, value in entries)
    suffixes = {value for kind, value in entries if kind == "domain" and not covered(value, known)}
    # A suffix makes everything below it redundant.
    suffixes = {value for value in suffixes if not covered(value.partition(".")[2], suffixes)}
    full = {value for kind, value in entries if kind == "full" and not covered(value, suffixes | known)}
    return sorted(full) + ["+." + value for value in sorted(suffixes)]


cn = {value for kind, value in bundled("CN") if kind == 2}
assert len(cn) > 1000
out = ["weave-policies 1", f"date {date}"]
for title, entries in (("ads", section("category-ads-all")), ("adult", section("category-porn")), ("cn", section("cn", cn))):
    assert 100 < len(entries) <= 8000
    out += ["@" + title, *entries]
    print(title, len(entries))
TARGET.parent.mkdir(exist_ok=True)
TARGET.write_text("\n".join(out) + "\n")
