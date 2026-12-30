#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
cache="$PWD/.download-cache"
model="$PWD/app/src/main/assets/model"
exe=$(find "$cache/linux-smoke" -type f -name sherpa-onnx-offline-tts -print -quit)
test -x "$exe"
libdir="$(dirname "$(dirname "$exe")")/lib"
export LD_LIBRARY_PATH="$libdir${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
if ! command -v ffmpeg >/dev/null; then
  sudo apt-get update
  sudo apt-get install -y ffmpeg
fi
out="$PWD/app/src/main/assets/wait-notices"
mkdir -p "$out"
# Same selected synthetic voice as the answer for every SID; normal rate 1x.
# Build-time only, no extra model load in the Android response path.
for sid in {0..9}; do
  mkdir -p "$out/$sid"
  while IFS=$'\t' read -r id phrase; do
    test -n "$phrase"
    "$exe" \
      --supertonic-duration-predictor="$model/duration_predictor.int8.onnx" \
      --supertonic-text-encoder="$model/text_encoder.int8.onnx" \
      --supertonic-vector-estimator="$model/vector_estimator.int8.onnx" \
      --supertonic-vocoder="$model/vocoder.int8.onnx" \
      --supertonic-tts-json="$model/tts.json" \
      --supertonic-unicode-indexer="$model/unicode_indexer.bin" \
      --supertonic-voice-style="$model/voice.bin" \
      --sid="$sid" --lang=ru --speed=1.0 --num-steps=8 --num-threads=2 \
      --output-filename="$cache/notice.wav" "$phrase" </dev/null > "$cache/notice.log" 2>&1
    ffmpeg -nostdin -hide_banner -loglevel error -y -i "$cache/notice.wav" -ac 1 -ar 16000 -af volume=0.65 -c:a pcm_s16le "$cache/notice-16.wav"
    # Repackage WAV to the canonical 44-byte PCM header used by WaveIO.
    python3 - "$cache/notice-16.wav" "$out/$sid/$id.wav" <<'PY'
import array,sys,wave
with wave.open(sys.argv[1]) as r:
    assert (r.getframerate(),r.getnchannels(),r.getsampwidth())==(16000,1,2)
    data=r.readframes(r.getnframes())
a=array.array('h',data)
if sys.byteorder!='little': a.byteswap()
assert 4000<=len(a)<=64000 and max(abs(v) for v in a)>100
# Bound peak without altering phonemes; native speech uses the same 0.65 scale.
peak=max(abs(v) for v in a)
if peak>21299:
    a=array.array('h',(round(x*21299/peak) for x in a))
    if sys.byteorder!='little': a.byteswap()
    data=a.tobytes()
with wave.open(sys.argv[2],'wb') as w:
    w.setparams((1,2,16000,0,'NONE','not compressed'))
    w.writeframes(data)
print(sys.argv[2], len(data)//2, 'samples')
PY
  done < app/src/main/assets/wait-notice-catalog.tsv
done
test "$(find "$out" -type f -name '*.wav' | wc -l)" -eq 30
