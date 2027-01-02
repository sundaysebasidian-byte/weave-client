"""Compare exact equivalent successfully compiled offline policies.
No endpoint, network, host service or production configuration is used.
Each observation is a fresh owned process, four pairs in AB/BA order.
"""
import json
import re
import statistics
import subprocess

EXE = "./target/release/examples/logic_profile"
TIME = "/usr/bin/time"
SIZES = (128, 2048, 10000)
ORDERS = (("indexed", "logical"), ("logical", "indexed"),
          ("indexed", "logical"), ("logical", "indexed"))
KEYS = ("bytes", "compile_ns", "lookup_ns", "compile_rss_kib",
        "lookup_rss_kib", "queries", "matched")


def run(mode, pairs, executable=EXE):
    result = subprocess.run(
        [TIME, "-f", "RESOURCE %M %U %S", executable, mode, str(pairs)],
        check=True, capture_output=True, text=True, timeout=30,
    )
    fields = result.stdout.strip().split()
    assert fields[:3] == ["LOGIC_PROFILE", mode, str(pairs)], fields[:3]
    assert len(fields) == 10
    values = dict(zip(KEYS, map(int, fields[3:]), strict=True))
    assert values["queries"] == 2048
    assert values["matched"] == (768 if mode.startswith("mixed-") else 1536)
    assert all(values[key] > 0 for key in KEYS)
    resource = re.fullmatch(r"RESOURCE (\d+) (\d+\.\d+) (\d+\.\d+)", result.stderr.strip())
    assert resource is not None, result.stderr
    values["peak_rss_kib"] = int(resource[1])
    values["cpu_seconds"] = float(resource[2]) + float(resource[3])
    assert values["peak_rss_kib"] > 0
    return values


if __name__ == "__main__":
    for size in SIZES:
        observations = []
        for index, order in enumerate(ORDERS):
            pair = {mode: run(mode, size) for mode in order}
            observations.append(pair)
            print("LOGIC_PAIR", json.dumps({"size": size, "pair": index + 1,
                                            "order": order, **pair}, sort_keys=True))
        summary = {}
        for field in ("bytes", "compile_ns", "lookup_ns", "compile_rss_kib",
                      "lookup_rss_kib", "peak_rss_kib", "cpu_seconds"):
            summary[field] = {
                mode: statistics.median(pair[mode][field] for pair in observations)
                for mode in ("indexed", "logical")
            }
            summary[field]["paired_delta"] = statistics.median(
                pair["logical"][field] - pair["indexed"][field] for pair in observations
            )
        print("LOGIC_SUMMARY", json.dumps({"size": size, **summary}, sort_keys=True))
    print("WEAVE_CORE_LOGIC_PROFILE_GREEN paired=12 processes=24 queries=49152 decision-oracle")
