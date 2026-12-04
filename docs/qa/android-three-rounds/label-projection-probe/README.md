# Rejected CPU experiment: scoped group label projection

The RouteNodeNames path maps exact provider-scoped identities to unmodified display strings. The trial removed temporary grouped lists when building the selected-name lookup. No changes to search, network operations or the actual shipping function were made. Run LabelProjectionProbe.java against the app's compiled debug classes and the separately compiled RouteNodeNamesTrial.kt on a JVM. [Raw samples](raw.tsv) include all unfavorable results.

On the same Mac + Temurin 17 JVM, four independent processes used AB, BA, BA, AB order; each processed identical fixture lists and six alternating measured pairs. Each warm block reported mean microseconds and thread-allocated bytes per operation. The table is across 24 warm blocks per build/profile (not 24 end-to-end draws). 600 seeded data sets per process checked byte-equivalent output order/name and cancellation behavior through the production baseline and trial.

| All catalog rows / requested labels | Original µs | Trial µs | Median paired delta µs | Pairs where trial faster | Bytes allocated, original → trial |
|---|---:|---:|---:|---:|---:|
| 256 / 12 | 5.69 | 2.545 | −0.43 | 18/24 | 3,784 → 2,256 |
| 4,096 / 16 | 23.96 | 29.21 | +0.35 | 9/24 | 3,888 → 2,648 |
| 16,384 / 80 | 114.02 | 106.175 | −7.76 | 17/24 | 11,880 → 9,792 |

Decision: retain the original. Smaller temporary allocations and equivalent output are real on this fixture, but CPU results do not hold across sizes; no real Android frame improvement was measured. Do not introduce a threshold or report a universal acceleration from these data.
