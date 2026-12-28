#!/bin/bash
set -euo pipefail
fork="$1"; [[ "$fork" =~ ^[123]$ ]]
q="$GITHUB_WORKSPACE/control/tools/qa-b197-isolated-host"
src="$GITHUB_WORKSPACE/source"
o="$RUNNER_TEMP/b197-isolated-fork-$fork"
mkdir -m 700 "$o"
python3 -B "$q/guard.py" new "$src" > "$o/overlay.json"
# Test only; compile dependencies of the first test task once. Later invocations request
# only the test task to rerun. No parallel tasks/measurement, no alternate fixture.
export WEAVE_QA_FORK="$fork"
cd "$src"
# On later exact sequential forks remove ONLY eight already-copied task-owned XML outputs.
# This guarantees a failed later Gradle task cannot accidentally preserve earlier measurements.
if (( fork > 1 )); then
 previous="$RUNNER_TEMP/b197-isolated-fork-$((fork-1))"
 for f in "$previous"/TEST-*.xml; do
  n="${f##*/}"
  p="app/build/test-results/testDebugUnitTest/$n"
  test -f "$p" && test ! -L "$p" && cmp -s "$p" "$f"
  rm -- "$p"
 done
fi
start=$(date +%s%N)
set +e
./gradlew --no-daemon --no-configuration-cache --no-parallel --max-workers=1 --console=plain \
 --init-script "$q/init.gradle" :app:testDebugUnitTest --rerun \
 --tests io.weave.client.benchmark.Android197HostBenchmarkTest \
 --tests io.weave.client.core.diagnostics.Android197TrafficBenchmarkTest \
 --tests io.weave.client.benchmark.Android197AdditionalHostBenchmarkTest \
 --tests io.weave.client.subscription.StoredUsageActualHostBenchmarkTest \
 --tests io.weave.client.subscription.StoredUsageDecoderOverflowTest \
 --tests io.weave.client.core.quality.ThroughputSamplesTest \
 --tests io.weave.client.core.diagnostics.LatencyReport197HostWorkloadTest \
 --tests io.weave.client.ui.NodeMetricSort197HostWorkloadTest > "$RUNNER_TEMP/b197-isolated-fork-$fork.gradle.log" 2>&1
rc=$?
set -e
end=$(date +%s%N)
printf '%s\n' "$GITHUB_SHA" "$GITHUB_RUN_ID" "$GITHUB_RUN_ATTEMPT" "$fork" "$start" "$end" "$rc" > "$o/binding.txt"
# Only known public synthetic test reports and sanitized Gradle task/status lines.
# Raw job log remains on official runner, not an additional uploaded file.
grep -E '^BUILD197-DIAG-TASK-GRAPH :[^[:space:]]+ [A-Za-z0-9_.$]+$|^> Task :[^[:space:]]+( (UP-TO-DATE|FROM-CACHE|NO-SOURCE|SKIPPED|FAILED))?$|^BUILD (SUCCESSFUL|FAILED) in [0-9hms ]+$' "$RUNNER_TEMP/b197-isolated-fork-$fork.gradle.log" > "$o/tasks.txt" || true
: > "$o/missing.txt"
for cls in \
 io.weave.client.benchmark.Android197HostBenchmarkTest \
 io.weave.client.core.diagnostics.Android197TrafficBenchmarkTest \
 io.weave.client.benchmark.Android197AdditionalHostBenchmarkTest \
 io.weave.client.subscription.StoredUsageActualHostBenchmarkTest \
 io.weave.client.subscription.StoredUsageDecoderOverflowTest \
 io.weave.client.core.quality.ThroughputSamplesTest \
 io.weave.client.core.diagnostics.LatencyReport197HostWorkloadTest \
 io.weave.client.ui.NodeMetricSort197HostWorkloadTest; do
 f="TEST-$cls.xml"; p="app/build/test-results/testDebugUnitTest/$f"
 if [[ -f "$p" && ! -L "$p" ]] && [[ $(wc -c < "$p") -gt 0 && $(wc -c < "$p") -le 2097152 ]]; then
  cp "$p" "$o/$f"
 else printf '%s\n' "$f" >> "$o/missing.txt"; fi
done
python3 -B "$q/guard.py" new "$src" > "$o/post-overlay.json"
(cd "$o"; sha256sum *.json *.txt TEST-*.xml > SHA256SUMS) || true
if [[ "$rc" != 0 ]]; then
 # Failure details stay in original Github job output; no credentials in uploaded receipt.
 tail -n 120 "$RUNNER_TEMP/b197-isolated-fork-$fork.gradle.log"
 exit "$rc"
fi
test ! -s "$o/missing.txt"
python3 -B "$q/read_diagnostic.py" one "$o" "$src" "$fork" > "$o/result.json"
