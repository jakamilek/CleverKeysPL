set -eu
getjar() {
  path=$1/$2/$3/$2-$3.jar
  url=https://repo.maven.apache.org/maven2/$path
  curl -fsSL --retry 2 "$url" -o kot/$2.jar
  echo "$(curl -fsSL --retry 2 "$url.sha1")  kot/$2.jar" | sha1sum -c -
}
getjar org/jetbrains/kotlin kotlin-compiler-embeddable 2.1.20 &
getjar org/jetbrains/kotlin kotlin-stdlib 2.1.20 &
getjar org/jetbrains/kotlin kotlin-script-runtime 2.1.20 &
getjar org/jetbrains/kotlin kotlin-reflect 1.6.10 &
getjar org/jetbrains/intellij/deps trove4j 1.0.20200330 &
getjar org/jetbrains/kotlinx kotlinx-coroutines-core-jvm 1.8.0 &
getjar org/jetbrains annotations 13.0 &
wait
