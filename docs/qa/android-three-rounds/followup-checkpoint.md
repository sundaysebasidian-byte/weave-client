# Android follow-up checkpoint · 2026-12-04 UTC

Code and tests: `10db13aeb93c69b971cf4e0d09746a967a00a1ff`, adapted from the reproducible three-round baseline `8de9c6b05711fc174d348ba9d6350e2ca92fb367`. No network, update, credential, authorization, VPN lifecycle or design changes. No release.

## Historic regressions and one remaining stale display

| Source | Rechecked against the shipping entry point |
|---|---|
| 0.4.1 fix 1 and `b0ed0b0`, draft survives config change | The existing group editor device test ran successfully: keep the opening epoch and typed name when a profile changes, suppress editing while a save is pending, and retain the draft after a stale save rejection. Its separate missing-member scenario preserved the edit and saved only the intended membership. The newly generated selections use the real draft functions: provider identity and failover order distinguish same-name/same-ID groups, leaving the original selection unchanged. |
| 0.4.1 fix 1, clear old recommendations | Previously only a new revision, group or profile retired the rating state. A mirrored connection can be unavailable while still carrying the same revision. The presentation now retires recommendation/busy state on that transition as well. The screen's production recommendation function is still the default; the test provides synthetic ratings and a private status flow. All four tested changes (profile, groups, revision, and same-revision loss of connection) hide the stale row, without suppressing valid ratings on their original setup. A late result from a retired checker cannot cross the profile replacement even when the fixture ignores cancellation. |
| `e50dbfa` / chooser freshness and cancellation | Twelve enumerated close/replacement/cancellation combinations call the real request-claim function with a deliberately delayed readiness check. The original owner either claims once or leaves the pending request unchanged. No device operation is dispatched. |

[Actual API 36 instrumentation receipt](followup-device-tests.tsv): 4/4 device tests, two new recommendation cases and two existing draft cases. Dedicated debug APK SHA-256 `ed2ee85e451de26fafc38cb0294b35e7c5ceddd93ed854cd5d6118f17bd300f7`; instrumentation APK `7c6661b326aebc05d505212dc100476e4894dde594136424daeda61f0eb0d78d`. These are not production packages. [JVM receipts](followup-unit-suites.tsv): 1,171/1,171, no failures, errors or skips; 29 new JVM property methods cumulative. A combined build + test attempt earlier in this follow-up failed one pre-existing wall-clock fake-connection test (expected close count 9, observed 10). The fixture increments using separate latch-check and countdown calls. No diagnostic code or test outcome was overridden; this final entire suite ran serially after the emulator stopped.

## Cold-start timeline

[36 individual and paired-launch samples](cold-trace-samples.tsv) for the **original optimized APK pair** in [device-report.md](device-report.md). This is not a benchmark of the later recommendation fix. Same SwiftShader ARM64 API 36 guest, AOT speed compiled after each replacement, setup unlocked, same empty profile. Each of six adjacent crossover pairs has three process-cold launches per build. Android event timestamps are relative to the matching main-process start; host load is an observation, not a correction. `am start -W` measures the first reported Activity draw, not Home-ready or fully interactive.

| Metric in ms (18 per build, p50 / p95) | Original | Candidate |
|---|---:|---:|
| First Activity draw, Android `TotalTime` | 236.5 / 432 | 262.5 / 552 |
| Process start → `onResume` callback | 71.5 / 171 | 87.5 / 168 |
| `onResume` → first-draw event | 130 / 312 | 151 / 364 |

Candidate minus original paired block medians: +114, +2, −16, −104, −147, +190 ms. Individual outliers are real in the guest; p95 here is the maximum at n=18. The three slowest candidate runs spent 296–364 ms between onResume and first draw: this interval includes scheduling, Compose and rendering. The top-resumed event does not certify the app content is already rendered. Host load spanned 4.28–10.12 and the paired direction was split three faster/three slower. A first-draw tail caution remains. These data do not isolate a specific method or prove stable regression or speedup on a phone; no preload, logic cut or rewriting is justified by this trace alone.

Startup path inspection: `MainActivity.onCreate` sets a loading/recovery composition; `loadProfile` reads the verified locale and startup state on IO; publishing `ReadyProfile` swaps in the ready screen; the view model then loads the subscription index and group profile asynchronously. The existing benchmark's first frame can come from the first stage. The monogram optimization runs only in Home composition with a displayed exit label. Directly measuring profile-ready/Home-ready and input-to-render latency on an approved quiet hardware runner is the next performance gate. No claim of 100× whole-app throughput, 50% code reduction, complete historical coverage, stable 120Hz or release eligibility.
