#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
cache="$PWD/.download-cache"
exe=$(find "$cache/linux-smoke" -type f -name sherpa-onnx-offline -print -quit)
test -x "$exe"
libdir="$(dirname "$(dirname "$exe")")/lib"
export LD_LIBRARY_PATH="$libdir${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
# Native Linux build, same runtime release and exact Android asset model.
"$exe" --nemo-ctc-model="$PWD/app/src/main/assets/gigaam/model.int8.onnx" \
 --tokens="$PWD/app/src/main/assets/gigaam/tokens.txt" --sample-rate=16000 --feat-dim=64 --num-threads=3 \
 "$PWD/app/src/main/assets/test_voice.wav" 2>&1 | tee "$cache/gigaam-smoke.txt"
python3 - "$cache/gigaam-smoke.txt" <<'PY'
import re,sys
s=open(sys.argv[1],encoding="utf-8").read().lower()
assert any(w in s for w in ("помощник","телефон","пользователь","запись","голос")), "Russian speech fixture was not decoded"
print("GigaAM-v4 native x64 model smoke passed; Android performance remains untested.")
PY
