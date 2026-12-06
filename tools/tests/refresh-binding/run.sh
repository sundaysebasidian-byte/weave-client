#!/usr/bin/env bash
# KOTLIN_COROUTINES_JAR points to the installed kotlinx-coroutines-core-jvm dependency.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
src="$here/../../../app/src/main/java/io/weave/client/subscription/RefreshBinding.kt"
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT
"${KOTLINC:-kotlinc}" -cp "${KOTLIN_COROUTINES_JAR:?provide kotlinx-coroutines-core-jvm}" "$src" "$here/Check.kt" -include-runtime -d "$out/check.jar"
java -cp "$out/check.jar:$KOTLIN_COROUTINES_JAR" io.weave.client.subscription.CheckKt
