# Android local startup improvement · 2026-12-04 UTC

One change passed a predeclared measured gate. In the Android 13+ already-migrated locale path, the same settings XML is parsed once rather than twice while MainActivity holds the existing profile lock. Only the migrated flag and legacy language observation share that snapshot. The legacy language access is still lazy for unsupported choices. An actual migration retains the fresh post-commit observation. No cross-process caching, profile protection, encryption, save ordering, network, permissions, node search, update behavior or UI changed. The later startup profile read remains a separate fresh transaction.

## Measured path

Baseline code `c5e04cf`; candidate differs by the two source files in this checkpoint. Both built as ARM64 debug acceptance APKs; AOT speed compilation requested for each replacement. Same dedicated offline Android 36 guest and same instrumentation APK. Fixture: explicit English system-app selection, matching legacy state and already-recorded migration; 96 deterministic favorite IDs, no real subscriptions/routes. Each recorded call happened in a freshly force-stopped test process before its first runtime-settings read. The backing filesystem is not necessarily cache-cold. Warm guest, thermal effects, ART and emulator scheduling still matter.

Baseline app SHA-256: `79d355d1492e924f4cc77c13b2ef2eca1ee9b8ced667b51f753b293a68c7f969`. Candidate: `9d154d026ced1354e8ad852d6b4da310ca027dc2b6001eaae4c84088220b4027`. Test APK, identical for both: `fb8891ec25bce86885e13560eace038969b2eb9b34a4bc6c0c7bca37dd8a2c0c`. These are not store/release artifacts.

12 samples per APK. Block order: original, candidate, candidate, original, candidate, original, original, candidate. Three samples per block. Times are in ms. At this sample size the nearest-rank p95 is the maximum, not a robust tail estimate.

| Actual local stage | Original median / max | Candidate median / max | Median change |
|---|---:|---:|---:|
| Locale sync CPU, calling thread | 10.492 / 16.880 | 7.785 / 14.536 | −25.8% |
| Locale sync wall time | 17.038 / 55.760 | 11.278 / 31.798 | −33.8% |
| Wall time through full local startup-profile read | 32.674 / 75.403 | 27.992 / 54.870 | −14.3% |

Paired CPU differences (candidate minus original block median) in ms: −2.110, **+1.725**, −5.064, −5.472. Paired full local path differences: −41.086, **+9.303**, −5.245, −6.255 ms. The predeclared gate was at least 10% lower median sync thread CPU, at least 3 of 4 pairs in the same direction, no clear slower full local path, and identical behavior in the actual Android verification. It passed. No pair was removed.

These numbers apply to the synchronous local inputs read before publishing ReadyProfile. They do not measure subscription-index completion, first Android frame, full Home-ready time, installed release binaries, scrolling, or a phone-wide acceleration.

## Matching correctness

Each APK passed the same four actual instrumentation checks: stable Japanese projection and the Arabic packaged locale remaining selected without overwriting the stored legacy choice; real Home availability after the profile/subscriptions load; the loading state while the production profile lock is busy; and recovery with no false Home followed by the normal retry. Each measured invocation also checked the final locale, unchanged synthetic favorites, empty routes and unchanged recovery status.

See [cold stage samples](startup-locale-cold-samples.tsv) and [matched device receipts](startup-locale-device-tests.tsv). The isolated guest was stopped and retired; no install, signing or release of any physical-user version.

The final full Android JVM suite passed [all 1,172 tests](startup-locale-unit-suites.tsv), including legacy language migration failure-and-retry cases.
