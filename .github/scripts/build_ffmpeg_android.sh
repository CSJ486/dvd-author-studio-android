#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
FFMPEG_VERSION="${FFMPEG_VERSION:-6.1.2}"
FFMPEG_SRC="${ROOT_DIR}/.native_build_src/ffmpeg-${FFMPEG_VERSION}"

SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}"
NDK_DIR="${ANDROID_NDK_HOME:-$(find "${SDK_ROOT}/ndk" -maxdepth 1 -mindepth 1 -type d 2>/dev/null | sort -V | tail -n 1)}"
if [ -z "$NDK_DIR" ] || [ ! -d "$NDK_DIR" ]; then
  echo "ERROR: ANDROID_NDK_HOME not found."
  exit 1
fi
if [ ! -d "$FFMPEG_SRC" ]; then
  echo "ERROR: FFmpeg source not found at $FFMPEG_SRC"
  exit 1
fi

HOST_TAG="linux-x86_64"
TOOLCHAIN="${NDK_DIR}/toolchains/llvm/prebuilt/${HOST_TAG}"
STRIP_BIN="${TOOLCHAIN}/bin/llvm-strip"
API="${ANDROID_API:-23}"
JOBS="$(nproc 2>/dev/null || echo 4)"

CPP_FFMPEG_BASE="${ROOT_DIR}/app/src/main/cpp/ffmpeg"
JNILIBS_BASE="${ROOT_DIR}/app/src/main/jniLibs"

build_ffmpeg_abi() {
  local ABI="$1"
  local TARGET="$2"
  local ARCH="$3"
  local CPU="$4"
  local EXTRA_ASM_FLAGS="$5"
  local EXTRA_CFLAGS="$6"

  local PREFIX="${CPP_FFMPEG_BASE}/${ABI}"
  local JNIDIR="${JNILIBS_BASE}/${ABI}"
  local BUILD_DIR="${ROOT_DIR}/.native_build_src/build_ffmpeg_${ABI}"

  if [ -f "${JNIDIR}/libavcodec.so" ] && [ -f "${PREFIX}/include/libavcodec/avcodec.h" ]; then
    echo "=== FFmpeg already built for ${ABI}, skipping ==="
    return 0
  fi

  echo "=== Building FFmpeg ${FFMPEG_VERSION} for ${ABI} (API ${API}) ==="
  rm -rf "$BUILD_DIR" "$PREFIX"
  mkdir -p "$BUILD_DIR" "$PREFIX" "$JNIDIR"

  # Ensure unversioned SONAMEs (libavcodec.so instead of libavcodec.so.60) for Android linker
  local CONFIGURE_WORK="${ROOT_DIR}/.native_build_src/ffmpeg-${FFMPEG_VERSION}"
  sed -i 's/^SLIBNAME_WITH_MAJOR=.*/SLIBNAME_WITH_MAJOR=\x27$(SLIBNAME)\x27/' "${CONFIGURE_WORK}/configure"
  sed -i 's/^LIB_INSTALL_EXTRA_CMD=.*/LIB_INSTALL_EXTRA_CMD=""/' "${CONFIGURE_WORK}/configure"
  sed -i 's/^SLIB_INSTALL_NAME=.*/SLIB_INSTALL_NAME=\x27$(SLIBNAME)\x27/' "${CONFIGURE_WORK}/configure"
  sed -i 's/^SLIB_INSTALL_LINKS=.*/SLIB_INSTALL_LINKS=""/' "${CONFIGURE_WORK}/configure"

  pushd "$BUILD_DIR" >/dev/null
  "${CONFIGURE_WORK}/configure" \
    --prefix="${PREFIX}" \
    --target-os=android \
    --arch="${ARCH}" \
    --cpu="${CPU}" \
    --enable-cross-compile \
    --cross-prefix="${TOOLCHAIN}/bin/llvm-" \
    --cc="${TOOLCHAIN}/bin/${TARGET}${API}-clang" \
    --cxx="${TOOLCHAIN}/bin/${TARGET}${API}-clang++" \
    --ar="${TOOLCHAIN}/bin/llvm-ar" \
    --nm="${TOOLCHAIN}/bin/llvm-nm" \
    --ranlib="${TOOLCHAIN}/bin/llvm-ranlib" \
    --strip="${STRIP_BIN}" \
    --sysroot="${TOOLCHAIN}/sysroot" \
    --enable-shared \
    --disable-static \
    --disable-programs \
    --disable-doc \
    --disable-debug \
    --disable-symver \
    --disable-vulkan \
    --disable-indevs \
    --disable-outdevs \
    --enable-avdevice \
    --enable-avfilter \
    --enable-avformat \
    --enable-avcodec \
    --enable-swresample \
    --enable-swscale \
    --enable-pic \
    --enable-small \
    ${EXTRA_ASM_FLAGS} \
    --extra-cflags="-O2 -fPIC ${EXTRA_CFLAGS}" \
    --extra-ldflags="-Wl,-z,max-page-size=16384"

  make -j"${JOBS}" \
    SLIBNAME_WITH_MAJOR='$(SLIBNAME)' \
    SLIB_INSTALL_NAME='$(SLIBNAME)' \
    SLIB_INSTALL_LINKS=''
  make install \
    SLIBNAME_WITH_MAJOR='$(SLIBNAME)' \
    SLIB_INSTALL_NAME='$(SLIBNAME)' \
    SLIB_INSTALL_LINKS=''
  popd >/dev/null

  for lib in avcodec avformat avutil avfilter swscale swresample avdevice; do
    if [ -f "${PREFIX}/lib/lib${lib}.so" ]; then
      "${STRIP_BIN}" --strip-unneeded "${PREFIX}/lib/lib${lib}.so" || true
      cp -f "${PREFIX}/lib/lib${lib}.so" "${JNIDIR}/lib${lib}.so"
    fi
  done

  ls -lh "${JNIDIR}"
}

build_ffmpeg_abi "arm64-v8a" "aarch64-linux-android" "aarch64" "armv8-a" "" ""
build_ffmpeg_abi "armeabi-v7a" "armv7a-linux-androideabi" "arm" "armv7-a" "--disable-asm" "-mfloat-abi=softfp -mfpu=neon"
