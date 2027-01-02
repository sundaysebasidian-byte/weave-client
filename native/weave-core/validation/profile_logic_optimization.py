"""Compare exact old and new successful logical fixture on one native host.
The two executable paths are fixed private test artifacts built from the exact
recorded parent/current source. No shell, network, endpoints, or user input.
"""
import json
import statistics
from profile_logic import run, SIZES, EXE

BASELINE = "./target/logic-profile-before"
ORDERS = (
    ("before", "after", "indexed"),
    ("indexed", "after", "before"),
    ("after", "before", "indexed"),
    ("indexed", "before", "after"),
)
MODES = {"before": ("mixed-logical", BASELINE), "after": ("mixed-logical", EXE),
         "indexed": ("mixed-indexed", EXE)}
FIELDS = ("bytes", "compile_ns", "lookup_ns", "compile_rss_kib",
          "lookup_rss_kib", "peak_rss_kib", "cpu_seconds")

for size in SIZES:
    observations = []
    for index, order in enumerate(ORDERS):
        samples = {name: run(MODES[name][0], size, MODES[name][1]) for name in order}
        assert samples["before"]["bytes"] == samples["after"]["bytes"]
        assert len({sample["matched"] for sample in samples.values()}) == 1
        observations.append(samples)
        print("MIXED_LOGIC_OPT_PAIR", json.dumps({"size": size, "pair": index + 1,
                                            "order": order, **samples}, sort_keys=True))
    summary = {}
    for field in FIELDS:
        summary[field] = {
            name: statistics.median(pair[name][field] for pair in observations)
            for name in MODES
        }
        summary[field]["paired_after_minus_before"] = statistics.median(
            pair["after"][field] - pair["before"][field] for pair in observations
        )
        summary[field]["paired_after_minus_indexed"] = statistics.median(
            pair["after"][field] - pair["indexed"][field] for pair in observations
        )
    print("MIXED_LOGIC_OPT_SUMMARY", json.dumps({"size": size, **summary}, sort_keys=True))
print("WEAVE_CORE_MIXED_LOGIC_OPT_GREEN paired=12 processes=36 queries=73728 decision-oracle")
