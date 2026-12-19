#!/usr/bin/env bash
set -euo pipefail
if [[ $# != 2 || ! -f $1 || ! -f $2 ]]; then
    echo "Usage: bash $0 baseline-classes.jar candidate-classes.jar" >&2
    exit 2
fi
here=$(cd "$(dirname "$0")" && pwd)
temp=$(mktemp -d)
trap 'rm -rf "$temp"' EXIT
cache="${GRADLE_USER_HOME:-$HOME/.gradle}/caches/modules-2/files-2.1"
compiler=$(find "$cache"/org.jetbrains.kotlin/{kotlin-compiler-embeddable,kotlin-stdlib,kotlin-script-runtime}/2.3.21 \
    "$cache"/org.jetbrains.kotlin/kotlin-reflect "$cache"/org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm/1.9.0 \
    "$cache"/org.jetbrains/annotations -name '*.jar' | paste -sd: -)
cp "$1" "$temp/baseline.jar"
cp "$2" "$temp/candidate.jar"
for revision in baseline candidate; do
    module="$temp/$revision.jar"
    source="$temp/SubscriptionRefreshBench.kt"
    if [[ $revision == baseline ]]; then
        # Before shared prefix lookups, the UI constructed this map on each observed result.
        sed 's/subscriptionRefreshLookup(snapshot.results)/indexSubscriptionRefreshResults(snapshot.results)::get/' \
            "$here/SubscriptionRefreshBench.kt" > "$source"
    else
        cp "$here/SubscriptionRefreshBench.kt" "$source"
    fi
    java -cp "$compiler" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect \
        -Xfriend-paths="$module" -cp "$module:$compiler" "$source" -d "$temp/$revision-bench.jar"
done
for revision in baseline candidate candidate baseline; do
    echo "$revision"
    java -Xms128m -Xmx256m -cp "$temp/$revision-bench.jar:$temp/$revision.jar:$compiler" \
        io.weave.client.ui.SubscriptionRefreshBenchKt
done
