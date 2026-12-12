#!/bin/bash
set -eu
K=$1
D=$2
UD=$3
PACK=$4
SPLIT=$5
B=scripts/pl_swipe_bench
M=src/main/assets/openswipe/swipe-model.bin
echo "941272a7017229a73e07d1c0bd766757e739174db3a42fb622c26256b8c46110  $M" | sha256sum -c -
mkdir "$D"
python -B "$B/generate.py" "$D" "$PACK" "$K" --pdb "$UD" "$SPLIT"
java -Xmx2600m -cp "$K/*" ReplayKt geo "$D/keys.tsv" "$D/lex.tsv" "$D/traces" >"$D/geo.tsv" &
pid=$!
"$K/open" "$M" "$D/keys.tsv" "$D/lex.tsv" <"$D/traces" >"$D/open.tsv"
wait "$pid"
bash "$B/context.sh" "$K" "$D" "$UD"
