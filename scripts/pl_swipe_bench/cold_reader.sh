#!/bin/bash
set -eu
K=$1
PACK=$2
F=src/main/kotlin/tribixbite/cleverkeys
BASE=7bf71b613d583e725765bb2b2a1e66e24bebd211
git show "$BASE:$F/swipe/geometric/CkdtDictionaryReader.kt" |
  sed 's/object CkdtDictionaryReader/object PreviousReader/' >"$K/PreviousReader.kt"
java -Xmx2g -cp "$K/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect \
  -cp "$K/kotlin-stdlib-2.1.20.jar" -d "$K/cold.jar" "$K/PreviousReader.kt" \
  "$F"/swipe/geometric/*.kt "$F"/{UserWordFrequency,PredictionResult}.kt scripts/pl_swipe_bench/ColdReader.kt
run_reader() {
    java -Xms64m -Xmx192m -cp "$K/cold.jar:$K/kotlin-stdlib-2.1.20.jar" ColdReaderKt "$@"
}
for dict in "$PACK" src/main/assets/dictionaries/*_enhanced.bin; do
    run_reader verify "$dict"
done
for i in {1..5}; do
    for mode in old new new old; do
        run_reader "$mode" "$PACK"
    done
done
