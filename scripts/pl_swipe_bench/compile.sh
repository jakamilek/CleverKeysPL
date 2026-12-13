#!/bin/bash
set -eu
K=${1:?directory with Kotlin compiler jars and ONNX Runtime}
B=scripts/pl_swipe_bench
F=src/main/kotlin/tribixbite/cleverkeys/swipe
java -Xmx2g -cp "$K/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect \
  -cp "$K/kotlin-stdlib-2.1.20.jar:$K/onnxruntime-1.21.1.jar" -d "$K/replay.jar" \
  "$F"/{geometric,ctc}/*.kt "$F"/../{UserWordFrequency,PredictionResult}.kt "$F/OnnxCtcEmissionModel.kt" "$B/Replay.kt"
O=${2:?OpenSwipe clone}
test "$(git -C "$O" rev-parse HEAD)" = bd385eae89a2b427675e03920ebf2bf9e5597de2
git -C "$O" diff --quiet HEAD -- engine
g++ -std=c++20 -O3 -I"$O/engine/include" "$B/open.cpp" "$O"/engine/src/swipe_{beam,net,layout}.cpp -o "$K/open"
