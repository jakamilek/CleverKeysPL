#!/usr/bin/env bash
# Build the trial asset locally. No network access from the keyboard.
set -euo pipefail
export HF_HUB_DISABLE_TELEMETRY=1 HF_HUB_DISABLE_XET=1 HF_HUB_DOWNLOAD_TIMEOUT=150
venv=$(mktemp -d)
trap 'rm -rf "$venv"' EXIT
python3 -m venv "$venv"
"$venv/bin/pip" install -q torch==2.8.0 --index-url https://download.pytorch.org/whl/cpu
"$venv/bin/pip" install -q onnxruntime==1.21.1 onnx==1.17.0 numpy==2.2.6 tokenizers==0.22.1 huggingface-hub==0.36.0 safetensors==0.6.2
"$venv/bin/python" -u scripts/pl_tiny_context/v66/mobile.py src/main/assets/pl_spell
