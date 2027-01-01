#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
dir=app/src/main/assets/gigaam
mkdir -p "$dir"
rev=d39e2a200f596315acef7003d246b65a73e9a327
base="https://huggingface.co/ai-babai/gigaam-v4-onnx/resolve/$rev"
fetch() {
  curl --fail --location --retry 3 --output "$dir/$2.tmp" "$base/$1"
  mv "$dir/$2.tmp" "$dir/$2"
}
fetch ctc-e2e/model.int8.onnx model.int8.onnx
fetch ctc-e2e/tokens.txt tokens.txt
(cd "$dir"; sha256sum -c <<'SUM'
0f61ec8ca69517cb68e24531c5000053b80ab84cf7071cc294571edfae493462  model.int8.onnx
c6a37fab667d53c37e66835c90083808daa116c3993c5e93ce518b5a3896de6e  tokens.txt
SUM
)
for f in LICENSE LICENSE-APACHE-2.0 NOTICE; do fetch "$f" "$f"; done
printf '%s\n' "GigaAM-v4 CTC E2E INT8" "$base" "https://k2-fsa.github.io/sherpa/onnx/pretrained_models/offline-ctc/nemo/gigaam-v4.html" > "$dir/SOURCES.txt"
