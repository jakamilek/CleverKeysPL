set -eu
F="$R/src/main/kotlin/tribixbite/cleverkeys"
java -Xmx2g -cp 'kot/*' org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -cp kot/kotlin-stdlib.jar -d kot/replay.jar "$F"/swipe/geometric/*.kt "$F"/swipe/PolishHybrid.kt "$F"/{UserWordFrequency,PredictionResult}.kt HybridReplay.kt
