# Offline Android user-path measurements

Base: official source for Android 0.4.9, build 131 (`866600c`). Candidate production sources: `d0da1f5`. Both were built from source under identical `localOptimized` R8 ARM64 settings, installed with the same ephemeral fixture key; neither APK is a production release.

Original APK SHA-256: `8d750a6677d44928f68a5841e165368df9d25a88b31d278cc1b8ad5f285b88ce`; candidate: `e872e6955575d33f868205f891e9fa96865ed1de0e280a3e14634a9cc26851a8`. Original 21,317,202 bytes; candidate 21,316,802.

## First Activity draw

All milliseconds. Force-stop before cold launch; for warm, recreate the activity via NEW_TASK | CLEAR_TASK, without killing the process. Warm samples require Android to explicitly report WARM and the PID to remain unchanged. These values are the first reported Activity draw, not a Home-ready milestone. Startup may first draw the loading/recovery shell while the profile is read. Returning to an already open task did not provide Android TotalTime: raw shell wait times are retained separately and excluded from both metrics. p95 = nearest rank.

| Path | Original n | Original p50 / p95 | Candidate n | Candidate p50 / p95 |
|---|---:|---:|---:|---:|
| COLD | 24 | 599.5 / 782 | 24 | 600 / 960 |
| WARM | 24 | 132 / 168 | 24 | 132 / 169 |

## Settings scroll

720 × 1280, 320 dpi, API 36 ARM64, two guest cores, 1536 MiB, software SwiftShader. An isolated, restricted-network guest used an empty synthetic profile with airplane mode on. After each APK replacement ART compiled in speed mode. Five equal-duration alternating swipes per recorded run. Confirmation and calibration first warmed the screen with six gestures and reset scroll position before each of two recorded runs per block. Recordable HWUI frames are a bounded ring, not the full stream. Completed ms = FrameCompleted − IntendedVsync; late = completed after FrameDeadline. The run is not a phone FPS test. Same-APK rows install the original for **both** labels.

| Series | Scheduled label | APK | Frames | p50 / p95 ms | Late | Median guest CPU |
|---|---|---|---:|---:|---:|---:|
| initial | original | original | 477 | 58.95 / 102.44 | 36.27% | not recorded |
| initial | candidate | candidate | 480 | 69.66 / 101.75 | 46.04% | not recorded |
| confirm | original | original | 896 | 66.89 / 122.05 | 53.12% | 45.47% |
| confirm | candidate | candidate | 899 | 71.29 / 115.29 | 56.51% | 48.9% |
| same-apk | original | original | 863 | 91.2 / 133.07 | 81.23% | 52.21% |
| same-apk | candidate | original | 847 | 92.11 / 145.67 | 78.87% | 52.78% |

confirm adjacent paired block p50 differences (scheduled candidate − original; ms): 2, -0.77, 16.23, -6.99. Positive is slower.

same-apk adjacent paired block p50 differences (scheduled candidate − original; ms): 13.68, -6.33, 0.03, 2.87. Positive is slower.

Device eligibility: both optimized builds opened Home and Settings with the same app-owned semantics, text, descriptions, class and bounds across the primary eight blocks. The app-content Settings RGB crop (x=0,y=72,w=720,h=1120) from one frame per APK was bit-identical, SHA-256 `17049c48474abd4a25982db13ea66eb6ce22a873d98360c390085e77a3d302a7`. Only these states, on this configuration, were compared.

Raw inputs: [launch samples](launch-samples.tsv), [retained frame samples](settings-frame-samples.tsv), [block order, host load and guest CPU](settings-blocks.tsv). Local full gfxinfo, XML and diagnostic logs are retained.

## Interpretation and app navigation

No demonstrated app-wide speedup. The startup medians are essentially identical, but the candidate's cold-launch p95 is 178 ms higher in these 24 samples. Both Settings samples give a higher candidate median, while the second crossed pair comparison is split 2:2 and the p95 direction reverses relative to the cold launch. Even installing the same original APK in every block produced double-digit differences between adjacent block medians. These timings do not establish a stable source-level scroll regression, but do not rule one out either. Confirm cold-launch tails and frame pacing on a quiet, hardware-rendered test device before making release-performance claims.

The synthetic API 36 device also exercised the [system-back property](../../../tools/android-offline-tab-back-property.py) outside the timed workloads: from each of Routing, Subscriptions and Settings, a system back event kept Weave open and restored the disconnected Home screen. All three pages passed with both original and candidate. It does not cover back navigation with a modal open, translated layouts, real subscriptions or non-empty settings.
