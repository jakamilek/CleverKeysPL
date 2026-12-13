set -eu
python validate_mobile.py
sed 's/maxResults=15/maxResults=10/' HybridReplay.kt > MobileReplay.kt
sed 's/replay.jar/mobile.jar/;s/HybridReplay.kt/MobileReplay.kt/' build.sh | bash
java -Xmx2200m -cp 'kot/mobile.jar:kot/kotlin-stdlib.jar' tribixbite.cleverkeys.swipe.MobileReplayKt m- > m-hybrid.tsv
F="$R/src/main/kotlin/tribixbite/cleverkeys"
sed '/langpack/d; /    data class Slate/,$d' "$F/SwipeSurfaceVariants.kt" > Fold.kt
echo '}' >> Fold.kt
java -Xmx1g -cp 'kot/*' org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -cp kot/kotlin-stdlib.jar -d kot/check.jar "$F/TinyPolishModel.kt" "$F/ai/HerbertCasePolicy.kt" Fold.kt MobileCheck.kt
java -cp 'kot/check.jar:kot/kotlin-stdlib.jar' tribixbite.cleverkeys.MobileCheckKt
