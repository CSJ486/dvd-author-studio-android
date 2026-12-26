#!/usr/bin/env bash
set -euo pipefail

# Cross-compile FFmpeg shared libraries for Android NDK (arm64-v8a, armeabi-v7a)
# Usage: ANDROID_NDK_HOME=/path/to/ndk FFMPEG_SRC=/path/to/ffmpeg ./build_ffmpeg_android.sh

: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME}"
: "${FFMPEG_SRC:?Set FFMPEG_SRC to extracted FFmpeg source tree}"
API="${ANDROID_API:-23}"
OUT_BASE="${PWD}/../app/src/main/cpp/ffmpeg"
HOST_TAG="linux-x86_64"
TOOLCHAIN="${ANDROID_NDK_HOME}/toolchains/llvm/prebuilt/${HOST_TAG}"

build_abi() {
  local ABI="$1"
  local TARGET="$2"
  local ARCH="$3"
  local CPU="$4"
  local PREFIX="${OUT_BASE}/${ABI}"

  echo "=== Building FFmpeg for ${ABI} (API ${API}) ==="
  pushd "${FFMPEG_SRC}" >/dev/null
  make distclean || true
  ./configure \
    --prefix="${PREFIX}" \
    --target-os=android \
    --arch="${ARCH}" \
    --cpu="${CPU}" \
    --enable-cross-compile \
    --cross-prefix="${TOOLCHAIN}/bin/${TARGET}-" \
    --cc="${TOOLCHAIN}/bin/${TARGET}${API}-clang" \
    --cxx="${TOOLCHAIN}/bin/${TARGET}${API}-clang++" \
    --sysroot="${TOOLCHAIN}/sysroot" \
    --enable-shared \
    --disable-static \
    --disable-programs \
    --disable-doc \
    --disable-avdevice \
    --enable-pic \
    --enable-small \
    --enable-encoder=mpeg2video,ac3,pcm_s16be,pcm_s24le,mp2,flac \
    --enable-muxer=dvd,mpeg2video,ac3,wav,aiff,flac \
    --enable-filter=scale,pad,crop,yadif,loudnorm,aresample
  make -j"$(nproc)"
  make install
  popd >/dev/null
}

build_abi "arm64-v8a" "aarch64-linux-android" "aarch64" "armv8-a"
build_abi "armeabi-v7a" "armv7a-linux-androideabi" "arm" "armv7-a"

echo "Done. Prebuilt FFmpeg libs written to ${OUT_BASE}"
