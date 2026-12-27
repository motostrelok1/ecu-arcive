#!/usr/bin/env bash
# Run in WSL Ubuntu, not Termux. Reuses the existing ONNX Runtime build.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK="${GIGAEDGE_WORK:-$HOME/gigaedge-work}"
SDK="${GIGAEDGE_SDK:-$WORK/giga-edge-sdk}"
NDK="${ANDROID_NDK_ROOT:-$WORK/android-ndk-r29}"
BUILD="$SDK/build_asr_android_arm64"
JOBS="${JOBS:-4}"
DIST="$WORK/asr-deploy"
test -d "$SDK"
test -f "$NDK/build/cmake/android.toolchain.cmake"
cd "$SDK"
# Do not replace an existing local probe's source file.
# Add dedicated targets if absent; the original SDK source stays backed up.
test -e CMakeLists.txt.before_honor || cp CMakeLists.txt CMakeLists.txt.before_honor
for target in asr_probe asr_server; do
    cp "$ROOT/native/$target.cpp" "$SDK/honor_$target.cpp"
    if ! grep -Eq "add_executable\\([[:space:]]*$target([[:space:]]|\\))" CMakeLists.txt; then
        printf '\n# HONOR ASSISTANT %s\nadd_executable(%s honor_%s.cpp)\ntarget_link_libraries(%s PRIVATE giga_edge_runtime)\n' "$target" "$target" "$target" "$target" >> CMakeLists.txt
    else
        echo "Target $target already exists; retaining its local source."
    fi
done
if [[ ! -f "$BUILD/giga_edge/CMakeCache.txt" ]]; then
    bash tools/scripts/build_giga_edge.sh --target-os android_arm64 \
      --ndk-root "$NDK" --android-api 33 --build-dir "$BUILD" \
      --build-onnxruntime --module "common features model" \
      --giga-edge-args "-DARCHIVE_SUPPORT=OFF" --skip-tests --jobs "$JOBS"
fi
cmake -S "$SDK" -B "$BUILD/giga_edge"
cmake --build "$BUILD/giga_edge" --target asr_probe asr_server --parallel "$JOBS"
mkdir -p "$DIST"
TOOL="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
for target in asr_probe asr_server; do
    cp "$BUILD/giga_edge/$target" "$DIST/$target"
    "$TOOL/bin/llvm-strip" --strip-unneeded "$DIST/$target"
done
cp "$TOOL/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so" "$DIST/"
ls -lh "$DIST"
