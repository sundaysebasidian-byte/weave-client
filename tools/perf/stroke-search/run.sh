#!/bin/bash
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(git -C "$here" rev-parse --show-toplevel)
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
cp "$here"/{Bench.kt,bridge.c,stroke.rs} "$tmp"
cd "$tmp"
src=app/src/main/java/io/weave/client/ui
for name in before after; do
    file() {
        if [ "$name" = before ]; then git -C "$repo" show "weave-next-v0.5.5:$src/$1.kt"; else cat "$repo/$src/$1.kt"; fi
    }
    {
        echo "package $name"
        echo 'import io.weave.client.domain.ProxyNode'
        file WeaveStrandGeometry | tail -n +2
        file CaseFoldSearch | tail -n +2
        file RoutePickerNodeOrder | sed -n '/^internal class RankedPickerNodes/,/^}/p; /^internal fun filterNamedPickerRows/,/^}/p'
    } >"$name.kt"
done
echo 'package io.weave.client.domain
data class ProxyNode(val name: String, val protocol: String)' > Node.kt
rustc -O --crate-type staticlib stroke.rs
clang -O3 -dynamiclib -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/darwin" bridge.c libstroke.a -o libstroke.dylib
cache="$HOME/.gradle/caches/modules-2/files-2.1"
cp=$(find "$cache"/org.jetbrains.kotlin/{kotlin-compiler-embeddable,kotlin-stdlib,kotlin-script-runtime}/2.3.21 "$cache"/org.jetbrains.kotlin/kotlin-reflect "$cache"/org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm/1.9.0 "$cache"/org.jetbrains/annotations -name '*.jar'|paste -sd: -)
java -cp "$cp" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -cp "$cp" *.kt -d bench.jar
java -cp "bench.jar:$cp" BenchKt
