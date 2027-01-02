"""Same-host old/new owned synthetic materialized-policy assessment."""
import json
import re
import statistics
import subprocess

BIN = {"original": "./target/materialized-profile-original",
       "streaming": "./target/materialized-profile-streaming",
       "after": "./target/release/examples/materialized_profile"}
SCENARIOS = (("mixed", 1000), ("domain", 100000),
             ("mixed", 100000), ("unused", 100000))
ORDERS = (("original", "streaming", "after"), ("after", "streaming", "original"),
          ("streaming", "after", "original"), ("original", "after", "streaming"))
KEYS = ("bytes", "compile_ns", "compile_ticks", "input_rss_kib", "compile_rss_kib",
        "retained_rss_kib", "lookup_ns", "lookup_rss_kib", "queries", "matched")
FIELDS = KEYS[:-2] + ("peak_rss_kib", "cpu_seconds")


def run(version, scenario, count):
    result = subprocess.run(
        ["/usr/bin/time", "-f", "RESOURCE %M %U %S", BIN[version], scenario, str(count)],
        capture_output=True, check=True, text=True, timeout=30,
    )
    fields = result.stdout.strip().split()
    assert fields[:3] == ["MATERIALIZED_PROFILE", scenario, str(count)]
    assert len(fields) == 13
    values = dict(zip(KEYS, map(int, fields[3:]), strict=True))
    assert values["queries"] == 2048
    assert 0 < values["matched"] < 2048
    resource = re.fullmatch(r"RESOURCE (\d+) (\d+\.\d+) (\d+\.\d+)", result.stderr.strip())
    assert resource is not None
    values["peak_rss_kib"] = int(resource[1])
    values["cpu_seconds"] = float(resource[2]) + float(resource[3])
    return values


ticks = int(subprocess.check_output(["getconf", "CLK_TCK"], text=True).strip())
assert ticks > 0
print("MATERIALIZED_TICKS_PER_SECOND", ticks)
for scenario, count in SCENARIOS:
    observations = []
    for index, order in enumerate(ORDERS):
        pair = {version: run(version, scenario, count) for version in order}
        assert len({result["bytes"] for result in pair.values()}) == 1
        assert len({result["matched"] for result in pair.values()}) == 1
        observations.append(pair)
        print("MATERIALIZED_PAIR", json.dumps({"scenario": scenario, "count": count,
                                               "pair": index + 1, "order": order, **pair},
                                              sort_keys=True))
    summary = {}
    for field in FIELDS:
        summary[field] = {
            version: statistics.median(pair[version][field] for pair in observations)
            for version in BIN
        }
        for reference in ("original", "streaming"):
            summary[field]["paired_delta_" + reference] = statistics.median(
                pair["after"][field] - pair[reference][field] for pair in observations
            )
    print("MATERIALIZED_SUMMARY", json.dumps({"scenario": scenario, "count": count, **summary},
                                             sort_keys=True))
print("WEAVE_CORE_MATERIALIZED_BORROWED_PROFILE_GREEN triples=16 processes=48 queries=98304")
