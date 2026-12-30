#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT="${1:-.third-party/pymicro_features-2.0.2}"
F="$ROOT/tensorflow/lite/experimental/microfrontend/lib"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
src=()
for n in kiss_fft_int16 fft fft_util filterbank filterbank_util frontend frontend_util log_lut log_scale log_scale_util noise_reduction noise_reduction_util pcan_gain_control pcan_gain_control_util window window_util; do src+=("$F/$n.cc");done
g++ -std=c++17 -O2 -shared -fPIC -DFIXED_POINT=16 -I "$ROOT" -I "$ROOT/kissfft"  app/src/main/cpp/frontend_bridge.cpp "${src[@]}" "$ROOT/kissfft/kiss_fft.cc" "$ROOT/kissfft/tools/kiss_fftr.cc" -o "$tmp/frontend.so"
python3 scripts/check_frontend.py "$tmp/frontend.so"
