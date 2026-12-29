#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
cache="$PWD/.download-cache"
model="$PWD/app/src/main/assets/model"
name=sherpa-onnx-v2.0.4-linux-x64-shared.tar.bz2
sha=941e4d2617bd6cc7a57c0b5db13d1066cecaf1972c500e885bbfd754d441f4d0
mkdir -p "$cache"
if ! (cd "$cache" && printf '%s  %s\n' "$sha" "$name" | sha256sum --check --status); then
  curl --fail --location --retry 3 --output "$cache/$name.tmp" "https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/$name"
  mv "$cache/$name.tmp" "$cache/$name"
fi
(cd "$cache" && printf '%s  %s\n' "$sha" "$name" | sha256sum --check)
mkdir -p "$cache/linux-smoke"
tar -xjf "$cache/$name" -C "$cache/linux-smoke"
exe=$(find "$cache/linux-smoke" -type f -name sherpa-onnx-offline-tts -print -quit)
test -x "$exe"
libdir="$(dirname "$(dirname "$exe")")/lib"
export LD_LIBRARY_PATH="$libdir${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
"$exe" \
  --supertonic-duration-predictor="$model/duration_predictor.int8.onnx" \
  --supertonic-text-encoder="$model/text_encoder.int8.onnx" \
  --supertonic-vector-estimator="$model/vector_estimator.int8.onnx" \
  --supertonic-vocoder="$model/vocoder.int8.onnx" \
  --supertonic-tts-json="$model/tts.json" \
  --supertonic-unicode-indexer="$model/unicode_indexer.bin" \
  --supertonic-voice-style="$model/voice.bin" \
  --sid=7 --lang=ru --speed=1.0 --num-steps=8 --num-threads=2 --debug=true \
  --output-filename="$cache/smoke.wav" "Сегодня хороший день." 2>&1 | tee "$cache/model-native.log"
python3 - "$model/tts.json" "$cache/smoke.wav" "$cache/model-native.log" <<'PY' | tee "$cache/model-smoke.txt"
import json, wave, sys, array, re
conf = json.load(open(sys.argv[1]))
expected = conf["ae"]["sample_rate"]
assert 8000 <= expected <= 96000, expected
log = open(sys.argv[3]).read()
num = re.search(r"Number of speakers:\s*(\d+)", log)
assert num is not None, "Missing native speaker count"
speakers = int(num.group(1))
assert speakers == 10, f"actual speakers={speakers}; expected UI 10"
with wave.open(sys.argv[2]) as w:
    rate, channels, width, n = w.getframerate(), w.getnchannels(), w.getsampwidth(), w.getnframes()
    assert rate == expected and channels == 1 and width == 2 and n > rate//4, (rate, channels, width, n, expected)
    pcm = array.array("h", w.readframes(n))
    if sys.byteorder != "little": pcm.byteswap()
    peak = max(abs(x) for x in pcm)
    assert peak > 100, peak
    print(f"MODEL_RATE={expected} MODEL_SPEAKERS={speakers} WAV_RATE={rate} SID=7 LANG=ru WAV_FRAMES={n} PEAK={peak}")
    print("Native Linux x64 synthesis OK; Android on-device validation remains pending.")
PY
