#!/usr/bin/env bash
# Existing working GigaEdge probe source is not yet in the GitHub archive.
# EDGE_PROBE_DIR must contain the original main.cpp and CMakeLists.txt.
set -euo pipefail
WORK="${GIGAEDGE_WORK:-$HOME/gigaedge-work}"
SDK="${GIGAEDGE_SDK:-$WORK/giga-edge-sdk}"
NDK="${ANDROID_NDK_ROOT:-$WORK/android-ndk-r29}"
PROBE="${EDGE_PROBE_DIR:-$WORK/probe}"
BUILD="$SDK/build_android_arm64"
test -f "$PROBE/main.cpp" && test -f "$PROBE/CMakeLists.txt" || {
    echo "Missing original edge_probe source. See docs/RECOVERY.md."; exit 1;
}
if [[ ! -f "$BUILD/install/include/llama.h" ]]; then
    cd "$SDK"
    bash tools/scripts/build_giga_edge.sh --target-os android_arm64 \
      --ndk-root "$NDK" --android-api 33 --build-llama-cpp \
      --llama-cpp-preset portable --module "common llm function_calling smart_home_ha personalization" \
      --giga-edge-args "-DARCHIVE_SUPPORT=OFF" --skip-tests --jobs "${JOBS:-4}"
fi
cmake -S "$PROBE" -B "$PROBE/build" -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-33 -DANDROID_STL=c++_shared \
  -DCMAKE_BUILD_TYPE=Release -DCMAKE_PREFIX_PATH="$BUILD/install"
cmake --build "$PROBE/build" --parallel "${JOBS:-4}"
mkdir -p "$WORK/edge-deploy"
cp "$PROBE/build/edge_probe" "$WORK/edge-deploy/"
TOOL="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
"$TOOL/bin/llvm-strip" --strip-unneeded "$WORK/edge-deploy/edge_probe"
cp "$TOOL/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so" "$WORK/edge-deploy/"
