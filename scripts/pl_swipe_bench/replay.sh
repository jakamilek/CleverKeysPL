#!/bin/bash
set -eu
K=$1
D=$2
M=$3
echo "941272a7017229a73e07d1c0bd766757e739174db3a42fb622c26256b8c46110  $M" | sha256sum -c -
pids=()
for engine in geo ctc; do
  java -Xmx2600m -cp "$K/*" ReplayKt "$engine" "$D/keys.tsv" "$D/lex.tsv" "$D/traces" >"$D/$engine.tsv" &
  pids+=($!)
done
"$K/open" "$M" "$D/keys.tsv" "$D/lex.tsv" <"$D/traces" >"$D/open.tsv" &
pids+=($!)
for pid in "${pids[@]}"; do wait "$pid"; done
