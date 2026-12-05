# Re-run the JVM label comparison

Use JDK 17 and the Kotlin/JVM compiler locally. No network, Android, credentials, or project build required. Run from the repository root (POSIX shell):

```sh
set -eu
P=docs/qa/android-three-rounds/monogram-probe
F=app/src/main/java/io/weave/client/domain/ExitMonogram.kt
T=$(mktemp -d)
for spec in before:866600c after:HEAD; do
  side=${spec%:*}; ref=${spec#*:}
  mkdir "$T/$side"
  git show "$ref:$F" > "$T/$side/ExitMonogram.kt"
  kotlinc "$T/$side/ExitMonogram.kt" -include-runtime -d "$T/$side/lib.jar"
  javac -cp "$T/$side/lib.jar" -d "$T/$side" "$P/MonogramBench.java"
done
javac -d "$T" "$P/Parity.java"
# Parity loads classes in isolated loaders. The Kotlin runtime is already inside each library.
java -cp "$T" Parity "$T/before/lib.jar" "$T/after/lib.jar" "$T/after/lib.jar"
for side in before after after before before after after before before after; do
  printf '%s ' "$side"
  java -cp "$T/$side:$T/$side/lib.jar" MonogramBench
done
```

These numbers reflect the host JVM and its JIT, not the entire Android application. Raw sample checksums compare the same workload within a run.
