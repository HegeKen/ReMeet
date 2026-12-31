#!/usr/bin/env bash
# ReMeet native build script (arm64-v8a / Android API 28+)
#
# Builds two self-contained JNI shared libraries into
#   androidApp/src/main/jniLibs/arm64-v8a/
#     libremeet_mt.so   - llama.cpp (translation / Hy-MT3 GGUF)   [A]
#     libremeet_asr.so  - transcribe.cpp (Qwen3-ASR) + wav2vec2.cpp (MMS/Wav2Vec2) [B]
#
# Usage:
#   scripts/build_native.sh          # build both
#   scripts/build_native.sh mt       # only libremeet_mt.so
#   scripts/build_native.sh asr      # only libremeet_asr.so
#   scripts/build_native.sh clean    # remove build dir + generated .so, then rebuild nothing
#
# Requirements: Android SDK + NDK 27.1.12297006 (or set ANDROID_NDK_HOME), CMake >= 3.22
# (uses $ANDROID_SDK_ROOT/cmake/<ver>/bin/cmake when present, else `cmake` from PATH).
# Never touches third_party/transcribe.cpp sources; the CMake build dir lives in
# /tmp/remeet-asr-build (override with REMEET_ASR_BUILD_DIR).

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT_DIR="$ROOT/androidApp/src/main/jniLibs/arm64-v8a"
ASR_SRC="$ROOT/third_party/transcribe.cpp"
MT_PREBUILT="$ROOT/third_party/llama.cpp-prebuilt/arm64-v8a"
ASR_BUILD="${REMEET_ASR_BUILD_DIR:-/tmp/remeet-asr-build}"
API_LEVEL=28
ABI=arm64-v8a

# ---------------------------------------------------------------- toolchain ---
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-/Users/hegeken/Library/Android/sdk}}"
NDK="${ANDROID_NDK_HOME:-}"
if [ -z "$NDK" ]; then
    for cand in "$SDK/ndk/27.1.12297006" "$SDK/ndk/29.0.13846066"; do
        if [ -d "$cand" ]; then NDK="$cand"; break; fi
    done
fi
if [ -z "$NDK" ] || [ ! -d "$NDK" ]; then
    NDK="$(ls -d "$SDK"/ndk/* 2>/dev/null | sort -V | tail -1 || true)"
fi
if [ -z "$NDK" ] || [ ! -d "$NDK" ]; then
    echo "error: Android NDK not found (set ANDROID_NDK_HOME)" >&2
    exit 1
fi

HOST_TAG=""
for tag in darwin-x86_64 linux-x86_64 windows-x86_64; do
    if [ -d "$NDK/toolchains/llvm/prebuilt/$tag" ]; then HOST_TAG="$tag"; break; fi
done
if [ -z "$HOST_TAG" ]; then
    echo "error: no llvm prebuilt toolchain under $NDK/toolchains/llvm/prebuilt" >&2
    exit 1
fi
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/$HOST_TAG"
CXX="$TOOLCHAIN/bin/aarch64-linux-android${API_LEVEL}-clang++"
if [ ! -x "$CXX" ]; then
    echo "error: compiler not found: $CXX" >&2
    exit 1
fi

CMAKE="${CMAKE_BIN:-}"
if [ -z "$CMAKE" ]; then
    CMAKE="$(ls -d "$SDK"/cmake/*/bin/cmake 2>/dev/null | sort -V | tail -1 || true)"
fi
if [ -z "$CMAKE" ] || [ ! -x "$CMAKE" ]; then
    CMAKE="$(command -v cmake || true)"
fi
if [ -z "$CMAKE" ] || [ ! -x "$CMAKE" ]; then
    echo "error: cmake not found (install SDK cmake or set CMAKE_BIN)" >&2
    exit 1
fi

JOBS="$(sysctl -n hw.ncpu 2>/dev/null || nproc 2>/dev/null || echo 4)"

COMMON_FLAGS=(-std=c++17 -O2 -fPIC -fvisibility=hidden -fvisibility-inlines-hidden
              -shared -static-libstdc++ -ffunction-sections -fdata-sections
              "-Wl,--gc-sections" "-Wl,--exclude-libs,ALL" "-Wl,--build-id=sha1")
COMMON_LIBS=(-lm -ldl -llog)

mkdir -p "$OUT_DIR"

# ------------------------------------------------------------------ [A] mt ---
build_mt() {
    echo "== [mt] building libremeet_mt.so (llama.cpp prebuilt static libs)"
    for f in libllama.a libggml.a libggml-base.a libggml-cpu.a; do
        if [ ! -f "$MT_PREBUILT/lib/$f" ]; then
            echo "error: missing prebuilt $MT_PREBUILT/lib/$f" >&2
            exit 1
        fi
    done
    "$CXX" "${COMMON_FLAGS[@]}" \
        -I"$MT_PREBUILT/include" -I"$MT_PREBUILT/include/ggml" \
        "$ROOT/native/mt/llama_jni.cpp" \
        -o "$OUT_DIR/libremeet_mt.so" \
        -Wl,--start-group \
        "$MT_PREBUILT/lib/libllama.a" \
        "$MT_PREBUILT/lib/libggml.a" \
        "$MT_PREBUILT/lib/libggml-base.a" \
        "$MT_PREBUILT/lib/libggml-cpu.a" \
        -Wl,--end-group \
        "${COMMON_LIBS[@]}" \
        -Wl,-z,max-page-size=16384
    "$TOOLCHAIN/bin/llvm-strip" --strip-unneeded "$OUT_DIR/libremeet_mt.so"
    echo "   -> $OUT_DIR/libremeet_mt.so ($(du -h "$OUT_DIR/libremeet_mt.so" | cut -f1))"
}

# ----------------------------------------------------------------- [B] asr ---
build_asr() {
    echo "== [asr] building transcribe.cpp static libs (CMake cross build, CPU only)"
    if [ ! -f "$ASR_SRC/CMakeLists.txt" ] || [ ! -f "$ASR_SRC/include/transcribe.h" ]; then
        echo "error: transcribe.cpp sources incomplete under $ASR_SRC" >&2
        exit 1
    fi
    "$CMAKE" -S "$ASR_SRC" -B "$ASR_BUILD" \
        -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
        -DANDROID_ABI="$ABI" \
        -DANDROID_PLATFORM="android-${API_LEVEL}" \
        -DANDROID_STL=c++_static \
        -DCMAKE_BUILD_TYPE=Release \
        -DCMAKE_POSITION_INDEPENDENT_CODE=ON \
        -DBUILD_SHARED_LIBS=OFF \
        -DTRANSCRIBE_BUILD_SHARED=OFF \
        -DTRANSCRIBE_BUILD_TESTS=OFF \
        -DTRANSCRIBE_BUILD_EXAMPLES=OFF \
        -DTRANSCRIBE_BUILD_TOOLS=OFF \
        -DTRANSCRIBE_BUILD_REAL_MODEL_TESTS=OFF \
        -DTRANSCRIBE_ENABLE_VALIDATION_HOOKS=OFF \
        -DTRANSCRIBE_METAL=OFF \
        -DTRANSCRIBE_VULKAN=OFF \
        -DTRANSCRIBE_CUDA=OFF \
        -DTRANSCRIBE_HIP=OFF \
        -DTRANSCRIBE_USE_OPENMP=OFF \
        -DTRANSCRIBE_USE_SYSTEM_BLAS=OFF \
        -DTRANSCRIBE_LTO=OFF \
        -DGGML_NATIVE=OFF \
        -DGGML_OPENMP=OFF \
        -DGGML_BLAS=OFF \
        -DGGML_METAL=OFF \
        -DGGML_VULKAN=OFF \
        -DGGML_CUDA=OFF \
        -DGGML_HIP=OFF \
        -DGGML_BUILD_TESTS=OFF \
        -DGGML_BUILD_EXAMPLES=OFF \
        -DGGML_CCACHE=OFF

    "$CMAKE" --build "$ASR_BUILD" --target transcribe -j"$JOBS"

    local libdir="$ASR_BUILD/src"
    local ggmldir="$ASR_BUILD/ggml/src"
    local -a asr_libs=("$libdir/libtranscribe.a")
    local l
    for l in "$ggmldir/libggml.a" "$ggmldir/libggml-base.a" "$ggmldir/libggml-cpu.a"; do
        if [ ! -f "$l" ]; then
            # some ggml layouts place libs directly under ggml/
            local alt="${l/$ggmldir/$ASR_BUILD/ggml}"
            if [ -f "$alt" ]; then l="$alt"; else
                echo "error: expected static lib not found: $l" >&2
                exit 1
            fi
        fi
        asr_libs+=("$l")
    done

    echo "== [asr] linking libremeet_asr.so"
    "$CXX" "${COMMON_FLAGS[@]}" \
        -I"$ASR_SRC/include" \
        -I"$ASR_SRC/ggml/include" \
        -I"$ROOT/native/asr/wav2vec2" \
        "$ROOT/native/asr/transcribe_jni.cpp" \
        "$ROOT/native/asr/wav2vec2/wav2vec2.cpp" \
        -o "$OUT_DIR/libremeet_asr.so" \
        -Wl,--start-group "${asr_libs[@]}" -Wl,--end-group \
        "${COMMON_LIBS[@]}" \
        -Wl,-z,max-page-size=16384
    "$TOOLCHAIN/bin/llvm-strip" --strip-unneeded "$OUT_DIR/libremeet_asr.so"
    echo "   -> $OUT_DIR/libremeet_asr.so ($(du -h "$OUT_DIR/libremeet_asr.so" | cut -f1))"
}

# -------------------------------------------------------------------- main ---
case "${1:-all}" in
    all)   build_mt; build_asr ;;
    mt)    build_mt ;;
    asr)   build_asr ;;
    clean)
        rm -rf "$ASR_BUILD"
        rm -f "$OUT_DIR/libremeet_mt.so" "$OUT_DIR/libremeet_asr.so"
        ;;
    *)
        echo "usage: $0 [all|mt|asr|clean]" >&2
        exit 2
        ;;
esac

echo "done."
