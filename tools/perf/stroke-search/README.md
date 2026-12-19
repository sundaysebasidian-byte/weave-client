# Stroke geometry and node edits

On Apple silicon with JAVA_HOME set to JDK 17, Clang, Rust and a populated Gradle cache
(after testDebugUnitTest), fetch tag weave-next-v0.5.5 and run
`bash tools/perf/stroke-search/run.sh`. The harness extracts both production algorithms,
uses the production node data class without its Compose annotation, verifies coordinates and result
parity, then rotates five workloads through 12 warmup and 31 timed batches.

* 20,000 connected frames per batch, 161 samples, fixed viewport, varying phase and radius.
  The experimental Rust library precomputes the fixed viewport and copies two float arrays
  through JNI. It is never packaged. This excludes path drawing, composition and GPU work.
* 160 edits per batch in a warm 10,000-node list with 100 Osaka rows. Repeat Osaka,
  Osaka-1, Osaka, Osaka-2. The second slot helps when correcting the last character.
  This excludes debounce, rendering, cold catalog preparation and first searches.

These are host medians of batch averages. Neither workload predicts phone FPS or startup time.
