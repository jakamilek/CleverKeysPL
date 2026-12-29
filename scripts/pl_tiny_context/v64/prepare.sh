#!/usr/bin/env bash
set -euo pipefail
fetch_ud() {
  local corpus="$1" rev="$2" part="$3" lower
  lower="${corpus,,}"
  curl -fsSL --retry 3 --max-time 150 --max-filesize 100000000 \
    "https://raw.githubusercontent.com/UniversalDependencies/UD_Polish-$corpus/$rev/pl_${lower}-ud-${part}.conllu" -o "${lower}-$part.conllu"
}
for part in train dev test; do
  fetch_ud LFG 9a0be46202ce87f0a507f427c52594c863a197e2 "$part"
done
for part in train test; do
  fetch_ud PDB 4a551ce2889daf07dae6027df0dd44670552ce87 "$part"
done
python3 -m venv .env
.env/bin/pip install -q torch==2.8.0 --index-url https://download.pytorch.org/whl/cpu
.env/bin/pip install -q transformers==4.57.6 numpy==2.2.6 sacremoses==0.1.1 sentencepiece==0.2.1 scipy==1.15.3
