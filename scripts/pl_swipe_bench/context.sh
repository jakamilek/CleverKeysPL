#!/bin/bash
set -eu
K=$1
D=$2
UD=$3
B=scripts/pl_swipe_bench
F=src/main/kotlin/tribixbite/cleverkeys
# Extract only the two thresholds, avoiding the Android predictor dependencies.
{
  echo 'package tribixbite.cleverkeys'
  echo 'object NextWordPredictor {'
  grep -E '^    const val MIN_LEARNED_(FREQUENCY|PROBABILITY) =' "$F/NextWordPredictor.kt"
  echo '}'
} >"$K/Thresholds.kt"
java -Xmx2g -cp "$K/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect \
  -cp "$K/kotlin-stdlib-2.1.20.jar" -d "$K/context.jar" "$K/Thresholds.kt" \
  "$F"/swipe/geometric/*.kt "$F"/swipe/{PolishHybrid,SwipeContextRescorer}.kt \
  "$F"/{UserWordFrequency,PredictionResult}.kt "$B/ContextReplay.kt"
python -B "$B/context_probe.py" "$D" "$UD" "$K"
