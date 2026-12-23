#!/usr/bin/env python3
"""Rebuilds the bundled service lists (app/src/main/assets/services/catalog.txt).

Usage: python3 tools/build-service-catalog.py <commit of MetaCubeX/meta-rules-dat, branch meta> <YYYY-MM-DD>
The categories and their source lists come from ServiceCatalog.kt. Note the commit in
docs/GEODATA_PROVENANCE.md.
"""
import re
import sys
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SOURCE = ROOT / "app/src/main/java/io/weave/client/routing/ServiceCatalog.kt"
TARGET = ROOT / "app/src/main/assets/services/catalog.txt"
commit, date = sys.argv[1:]
assert re.fullmatch(r"[0-9a-f]{40}", commit) and re.fullmatch(r"\d{4}-\d{2}-\d{2}", date)


def fetch(item):
    kind, name = item
    url = f"https://raw.githubusercontent.com/MetaCubeX/meta-rules-dat/{commit}/geo/{kind}/{name}.list"
    with urllib.request.urlopen(url, timeout=30) as response:
        return [line.strip() for line in response.read().decode().splitlines() if line.strip()]


out = ["weave-services 1", f"date {date}"]
categories = re.findall(r'^    [A-Z]+\("(\w+)", listOf\((.*?)\), listOf\((.*?)\)\)[,;]$', SOURCE.read_text(), re.M)
assert categories
with ThreadPoolExecutor(6) as pool:
    for category, sites, addresses in categories:
        for kind, names, header in (("geosite", sites, category), ("geoip", addresses, category + "/ip")):
            names = re.findall(r'"([^"]+)"', names)
            if not names:
                continue
            entries = dict.fromkeys(entry for part in pool.map(fetch, [(kind, name) for name in names]) for entry in part)
            out += ["@" + header, *entries]
            print(header, len(entries))
TARGET.parent.mkdir(exist_ok=True)
TARGET.write_text("\n".join(out) + "\n")
