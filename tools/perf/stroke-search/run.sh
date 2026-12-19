#!/bin/bash
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(git -C "$here" rev-parse --show-toplevel)
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
mode=${1:-}
baseline=weave-next-v0.5.5
if [[ $mode == --node-search ]]; then
    baseline=${2:?Provide the baseline git revision for node search}
else
    cp "$here"/{Bench.kt,bridge.c,stroke.rs} "$tmp"
fi
cd "$tmp"
src=app/src/main/java/io/weave/client/ui
for name in before after; do
    read_revision_source() {
        if [ "$name" = before ]; then git -C "$repo" show "$baseline:$src/$1.kt"; else cat "$repo/$src/$1.kt"; fi
    }
    {
        echo "package $name"
        echo 'import io.weave.client.domain.ProxyNode'
        echo 'import io.weave.client.domain.NodeDisplayName'
        if [[ $mode != --node-search ]]; then read_revision_source WeaveStrandGeometry | tail -n +2; fi
        read_revision_source CaseFoldSearch | tail -n +2
        read_revision_source ExitPresentation | sed -n '/^internal fun pickerDisplayName(/,/^}/p'
        read_revision_source RoutePickerNodeOrder | sed -n '/^internal class RankedPickerNodes/,/^}/p; /^internal fun filterNamedPickerRows/,/^}/p'
    } >"$name.kt"
    if [[ $mode == --node-search ]]; then
        mkdir "$name"
        sed "1s/^package .*/package $name/" "$here/../NodePickerSearchBench.kt" > "$name/NodePickerSearchBench.kt"
    fi
done
sed -n '1p; /^data class ProxyNode(/,/^)/p' "$repo/$src/../domain/Models.kt" > Node.kt
cp "$repo/$src/../domain/NodeDisplayName.kt" .
cache="$HOME/.gradle/caches/modules-2/files-2.1"
cp=$(find "$cache"/org.jetbrains.kotlin/{kotlin-compiler-embeddable,kotlin-stdlib,kotlin-script-runtime}/2.3.21 "$cache"/org.jetbrains.kotlin/kotlin-reflect "$cache"/org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm/1.9.0 "$cache"/org.jetbrains/annotations -name '*.jar'|paste -sd: -)
sources=(*.kt)
if [[ $mode == --node-search ]]; then sources+=(before/*.kt after/*.kt); fi
java -cp "$cp" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -cp "$cp" "${sources[@]}" -d bench.jar
if [[ $mode == --node-search ]]; then
    for name in before after after before; do
        echo "$name"
        java -Xms128m -Xmx256m -cp "bench.jar:$cp" "$name.NodePickerSearchBenchKt"
    done
else
    rustc -O --crate-type staticlib stroke.rs
    clang -O3 -dynamiclib -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/darwin" bridge.c libstroke.a -o libstroke.dylib
    java -cp "bench.jar:$cp" BenchKt
fi
