#!/bin/bash
set -eu
K=$1
PACK=$2
TEST=$3
DEV=$4
UD=$5
D=$6
B=scripts/pl_swipe_bench
F=src/main/kotlin/tribixbite/cleverkeys
mkdir "$D"
python -B "$B/generate.py" "$D" "$PACK" "$K" --pdb "$UD" non-nouns
java -Xmx2600m -cp "$K/replay.jar:$K/*" ReplayKt geo "$D/keys.tsv" "$D/lex.tsv" "$D/traces" >"$D/geo.tsv"
"$K/open" src/main/assets/openswipe/swipe-model.bin "$D/keys.tsv" "$D/lex.tsv" <"$D/traces" >"$D/open.tsv"
java -Xmx2g -cp "$K/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect \
  -cp "$K/kotlin-stdlib-2.1.20.jar" -d "$K/cases.jar" \
  "$F"/swipe/geometric/*.kt "$F"/swipe/PolishHybrid.kt \
  "$F"/{UserWordFrequency,PredictionResult}.kt "$B/CaseReplay.kt"
java -cp "$K/cases.jar:$K/kotlin-stdlib-2.1.20.jar" CaseReplayKt "$PACK" "$TEST" "$DEV" "$D"
