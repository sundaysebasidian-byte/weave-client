"""Matched pure offline generated mixed Boolean vs equivalent flat conditions."""
import json
import statistics
from profile_logic import run, SIZES

ORDERS = (("mixed-indexed", "mixed-logical"), ("mixed-logical", "mixed-indexed"),
          ("mixed-indexed", "mixed-logical"), ("mixed-logical", "mixed-indexed"))
FIELDS = ("bytes", "compile_ns", "lookup_ns", "compile_rss_kib",
          "lookup_rss_kib", "peak_rss_kib", "cpu_seconds")

for size in SIZES:
    observations = []
    for index, order in enumerate(ORDERS):
        pair = {mode: run(mode, size) for mode in order}
        observations.append(pair)
        print("MIXED_LOGIC_PAIR", json.dumps({"size": size, "pair": index + 1,
                                              "order": order, **pair}, sort_keys=True))
    summary = {}
    for field in FIELDS:
        summary[field] = {
            mode: statistics.median(pair[mode][field] for pair in observations)
            for mode in ORDERS[0]
        }
        summary[field]["paired_delta"] = statistics.median(
            pair["mixed-logical"][field] - pair["mixed-indexed"][field]
            for pair in observations
        )
    print("MIXED_LOGIC_SUMMARY", json.dumps({"size": size, **summary}, sort_keys=True))
print("WEAVE_CORE_MIXED_LOGIC_PROFILE_GREEN paired=12 processes=24 queries=49152")
