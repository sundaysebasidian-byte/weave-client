# Weave comparison
Baseline 3f8d6c1a8955382844473ba9d560b7189f006419. Compare matching release build types, ABI, dependency locks, emulator image, display refresh, compiler profile, device density, test fixture and UI route. Record artifact SHA256 independently: the script's --build-id is an operator-supplied label. No user phone or live subscription data. Restore equivalent snapshots before switching builds. Alternate baseline/candidate order; retain raw traces. Disable unrelated workloads; distinguish startup from warmed operation.

Example after installing each build on a disposable local emulator, seeding the same synthetic data, opening the same scrollable list and warming it once:

    python3 bench.py --serial emulator-5554 --package io.weave.client.next --build-id SHA --fixture-id synthetic-2000-v1 --screen nodes --repeats 7 > results.json

The script does not seed the screen or assert the visible route. Verify before each run, and check actually scrolling with the seeded data via screen recordings or screenshots. If no measured frames or frame ring buffers saturate, discard that run and use shorter segments or Perfetto. The app-local gfxinfo deadline metric is not equivalent to SurfaceFlinger display jank. Whole-app profiling must also account for VPN/service PIDs; current harness CPU and PSS cover the named process only. Do not add per-process peak PSS measured at different times. An idle service must not be compared with a connected one.

For subscription import, separately measure from tapping Import to last result on screen, label cold-process and cache-warm runs; use identical representative URL formats, Unicode, duplicates and 100/1k/10k-size synthetic fixtures. For search, compare from last key event to first frame containing correct final result at 512/2k/10k items; keep debounce costs inside interactive results, but exclude them in clearly labeled pure-function measurements. Check bit-for-bit or semantic output parity before timing. Use first-frame and fully-displayed startup separately, same profile state. Summarize per-run medians, P95/P99 frametimes and missed-deadline ratio on panel at 60/120Hz separately. Use repeated round-trip drain measurements for sustained CPU. Report ratios only from matched valid metrics. Device CPU load, memory and end-to-end speed are not inferred from host timings.

Host Kotlin microbenchmark: from this directory, run sh fetch-compiler.sh followed by sh host-search.sh /absolute/path/to/baseline. Compiler artifacts are Maven Central coordinates pinned to the app's Compose-plugin Kotlin version; SHA-256 manifest pins the exact downloaded bytes. Do not commit downloaded jars. Only the unmodified production search function and its InstalledApp data type are compiled into the host benchmark. Input mixes ASCII, Unicode, hits and misses; prebuilt records, warm HotSpot and an empty cancellation callback explicitly exclude app loading, UI, debounce, JNI conversion and index construction. Host baseline averages are per query over fixed mixed batches (median of 51 batch averages), not per-query latency percentiles. Rust candidate comparison must use precisely the same fixture and queries and include bridge/materialization cost where relevant.

## Subscription preparation

`SubscriptionPreparationBench.kt` benchmarks the production offline/remote preparation entry
points on the host JVM. Give its main method a round count and one of `block`, `json`, or
`canonical-checkpoint`. Every round imports a 256-node ordinary subscription, a 256-node inline
collection, a 128-node fixture with a fake download callback, a 96-node offline file and a
32-node URI list. All inputs are synthetic. Per call it records elapsed nanoseconds, allocated
bytes and a SHA-256 of the resulting provider text, metadata, counts and format.
Compile production sources and this file in the same Kotlin module, with the app's SnakeYAML
and coroutine dependencies. The allocation counter needs a HotSpot JDK. Compare identical
fixture digests and toolchains, alternate baseline/candidate within the same VM using isolated
application class loaders, warm both, and report the median total of each five-call round.
These measurements exclude network, encrypted persistence, the Android UI and device startup.
Do not extrapolate them to a percentage for the entire app or a device.

## Installed-app picker

Compile `InstalledAppSearchBench.kt`, `ui/InstalledAppSearch.kt`, `ui/CaseFoldSearch.kt` and the
`InstalledApp` data class from `apps/InstalledAppRepository.kt` in one Kotlin module. For a
standalone host run, extract the package line and data class declaration through its closing
parenthesis, omitting Android and Compose imports and annotations. Include the compile SDK
`android.jar` for the category constant. Use the same benchmark with each revision.

Run `io.weave.client.ui.InstalledAppSearchBenchKt` under JDK 17 in A/B/B/A order. Each process
warms up 12 batches, then reports the median of 31 batches of 32 four-edit sequences over
4,096 synthetic apps. Compare the returned row counts and the unrelated-query control.
The planned debounce is summed separately per sequence. Timings exclude that delay, Android
scheduling, Compose and drawing.

## Exit picker search

From the repository root, run `bash tools/perf/stroke-search/run.sh --node-search bee82454`
with JDK 17 and the Android Gradle dependency cache. This mode compiles
`NodePickerSearchBench.kt` with the search functions from the specified revision and the
working tree. It runs each in a fresh JVM with a 128–256 MiB heap in A/B/B/A order.
The fixture has 8,192 unambiguous names, including 128 with the same flag.
It checks each sequence against raw names and protocols, warms 10 batches, and reports
the median of 21 batches of eight four-edit sequences. The three workloads cover a flag
prefix, an ASCII prefix and unrelated searches. Timings exclude UI, debounce, ranking
and generation of hints for duplicate names.

## Subscription refresh progress

With JDK 17 and the project's Android Gradle cache, run
`./gradlew -PweaveDeviceTest=true -PweaveArm64Only=true :app:bundleDebugClassesToRuntimeJar`
in separate checkouts of the baseline (8ad13129) and candidate. Save each
`app/build/intermediates/runtime_app_classes_jar/debug/bundleDebugClassesToRuntimeJar/classes.jar`
and run `bash tools/perf/bench-subscription-refresh.sh baseline.jar candidate.jar`.

The benchmark runs the real batch, review counter and UI receipt lookup on the host,
using the original map lookup for the baseline. Each fresh JVM processes 512 synthetic
sources per batch and checks two cards after each receipt or every sixteenth receipt.
Compare matching checksums and the median of 31 groups of four batches after 20 warmups
in A/B/B/A order. Timings exclude storage, network, Compose and device rendering.

## Android startup

`startup.py` defaults to `--entry launcher` (MAIN and LAUNCHER). Use
`--entry component` for older runs that started the activity without an action.
Compare like entries, build types and DEX packaging. Android's TotalTime measures
the initial display, which may still show a profile check.

For a separate readiness check, run `HomeReadinessProbeTest` on the isolated
offline acceptance emulator with `-e weaveIsolatedEmulator 1`. It checks the
loaded profile, subscription and core checks, and the enabled Home action.
Its in-process timing includes Compose polling and excludes process startup.
