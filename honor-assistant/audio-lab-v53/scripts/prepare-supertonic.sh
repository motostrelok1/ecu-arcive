#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p .download-cache app/libs app/src/main/assets/model
base=https://github.com/k2-fsa/sherpa-onnx/releases/download
aar=sherpa-onnx-2.0.4.aar
model=sherpa-onnx-supertonic-3-tts-int8-2026-05-11
fetch() {
  local url="$1" name="$2" sha="$3"
  if ! (cd .download-cache && printf '%s  %s\n' "$sha" "$name" | sha256sum --check --status); then
    curl --fail --location --retry 3 --output ".download-cache/$name.tmp" "$url"
    mv ".download-cache/$name.tmp" ".download-cache/$name"
  fi
  (cd .download-cache && printf '%s  %s\n' "$sha" "$name" | sha256sum --check)
}
fetch "$base/v2.0.4/$aar" "$aar" 1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc
fetch "$base/tts-models/$model.tar.bz2" "$model.tar.bz2" 82fa96f91c4ef8abaae3a14a3f4153facf88bed821d1f7331cec2700f432c427
cp ".download-cache/$aar" app/libs/
tar -xjf ".download-cache/$model.tar.bz2" -C .download-cache
for name in duration_predictor.int8.onnx text_encoder.int8.onnx vector_estimator.int8.onnx vocoder.int8.onnx tts.json unicode_indexer.bin voice.bin; do
  test -s ".download-cache/$model/$name"
  cp ".download-cache/$model/$name" app/src/main/assets/model/
done
# Preserve upstream model notices as supplied in the verified release archive.
find ".download-cache/$model" -maxdepth 1 -type f \( -iname '*license*' -o -iname '*readme*' -o -iname '*notice*' \) -exec cp -t app/src/main/assets/model/ {} +
cat > app/src/main/assets/model/SOURCES.txt <<META
Engine: https://github.com/k2-fsa/sherpa-onnx/releases/tag/v2.0.4
Model: $base/tts-models/$model.tar.bz2
Upstream terms: https://github.com/supertone-inc/supertonic
For personal integration testing; verify redistribution terms before public release.
META
