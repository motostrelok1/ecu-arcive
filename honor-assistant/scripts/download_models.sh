#!/usr/bin/env bash
set -euo pipefail
WORK="${GIGAEDGE_WORK:-$HOME/gigaedge-work}"
HF="${HF_BIN:-$WORK/hf-env/bin/hf}"
mkdir -p "$WORK/models"
if [[ ! -x "$HF" ]]; then
    python3 -m venv "$WORK/hf-env"
    "$WORK/hf-env/bin/python" -m pip install -U huggingface_hub
    HF="$WORK/hf-env/bin/hf"
fi
"$HF" download ai-sage/GigaEdge-Models --include "asr/*" --local-dir "$WORK/models"
"$HF" download ai-sage/GigaEdge-LLM --include "function_calling/*" --local-dir "$WORK/models"
ls -lh "$WORK/models/asr/model" "$WORK/models/function_calling/model"
