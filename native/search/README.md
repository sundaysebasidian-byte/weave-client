# Installed app picker search experiment

This crate is **not linked into the APK**. It evaluates a possible native boundary before shipping JNI. The production candidate remains Kotlin: for catalogs above 512 rows, reuse ASCII-folded labels and package names from the second ASCII query onward; never normalize non-ASCII comparisons. Small catalogs and one-off searches keep the direct path. Preparation and scanning check coroutine cancellation every 128 rows. The cache belongs to the current picker/catalog, not the process.

The Rust candidate stores folded ASCII bytes contiguously, makes one decision per row, and asks the JVM to decide uncertain cases. A whole non-ASCII query should skip the boundary. This is deliberate: case-insensitive JVM matching is not equivalent to lowercasing both complete Unicode strings. Index batch offsets are zero-based and source order/duplicate rows are preserved.

## Checks

- `cargo test --locked`: ASCII/reference parity across 4,099 records, Unicode fallback, duplicates, field separation, empty input.
- `sh validation/check.sh`: OpenJDK reference vs. Rust over 2,048 rows and 14 multilingual queries. 9,413 definite native answers agree; 19,259 defer to the original JVM match out of 28,672. This dataset intentionally overrepresents non-ASCII labels.
- `./gradlew :app:testDebugUnitTest --tests io.weave.client.ui.InstalledAppSearchTest`: normal Android project's JVM tests. In a host-only setup compile the actual InstalledAppSearch.kt and InstalledAppSearchTest.kt with Kotlin 2.3.21, the InstalledApp data declaration and JUnit 4.13.2; all four tests passed. This doesn't verify Compose packaging or Android rendering.
- `cargo run --release --example timing`, `java validation/HostTiming.java [prepared]`: exploratory kernel-only controls. Use `validation/ActualKotlinTiming.kt` in the same Kotlin module as InstalledAppSearch.kt to compare the actual production search functions. All measures are local, synthetic host tests, not whole-app benchmarks.

## Observations (one x86_64 Linux host, OpenJDK 21)

Eight nonempty queries, 2,048 rows, identical IDs/checksum (72,540 matching rows over 20 batches), 10 warmup/51 measured batches. Actual Kotlin median per query 131 μs → 43 μs (~3.0×); p95 of batch averages 162 μs → 59 μs. Not per-frame or per-query tail latency. Rust decision-only median 33 μs, excluding JNI conversion, JVM output materialization and Unicode fallback; initial synthetic catalog construction 255 μs including formatting strings and 159,744 bytes reserved beyond the original model. Simplified Java decision-only timings were 99 μs (regionMatches) vs 16 μs (pre-folded String.contains). They do not include Kotlin's output list and are not substitutes for the production comparison.

The data supports avoiding repeated case folding, **not** moving this feature to Rust by default. No Android frame, RSS, CPU or battery measurement has been established. Existing 90 ms debounce on large catalogs remains unchanged.
