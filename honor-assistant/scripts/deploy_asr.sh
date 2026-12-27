#!/usr/bin/env bash
# Example: bash scripts/deploy_asr.sh "u0_aXXX@PHONE_IP"
# Installs ASR runtime in ~/assistant on the phone. Does not overwrite Python scripts.
set -euo pipefail
WORK="${GIGAEDGE_WORK:-$HOME/gigaedge-work}"
HOST="${1:?Usage: deploy_asr.sh user@phone_ip [port]}"
PORT="${2:-8022}"
DIST="$WORK/asr-deploy"
MODEL="$WORK/models/asr/model"
for name in asr_probe asr_server libc++_shared.so; do test -s "$DIST/$name"; done
for name in config.yaml model.onnx model.weights vocab.txt LICENSE.txt; do test -s "$MODEL/$name"; done
ssh -p "$PORT" "$HOST" 'mkdir -p ~/assistant/asr/model'
scp -P "$PORT" "$DIST/asr_probe" "$DIST/asr_server" "$DIST/libc++_shared.so" "$HOST:~/assistant/asr/"
scp -P "$PORT" "$MODEL/config.yaml" "$MODEL/model.onnx" "$MODEL/model.weights" "$MODEL/vocab.txt" "$MODEL/LICENSE.txt" "$HOST:~/assistant/asr/model/"
ssh -p "$PORT" "$HOST" 'cd ~/assistant/asr && chmod +x asr_probe asr_server && { printf "num_threads: 0\n"; cat model/config.yaml; } > model/config_probe.yaml && ls -lh asr_server model/model.weights'
