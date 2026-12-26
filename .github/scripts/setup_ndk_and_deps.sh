#!/usr/bin/env bash
set -euo pipefail

echo "=== Installing Ubuntu native build dependencies ==="
if command -v apt-get >/dev/null 2>&1; then
  sudo apt-get update -y
  sudo apt-get install -y --no-install-recommends \
    build-essential \
    pkg-config \
    autoconf \
    automake \
    libtool \
    nasm \
    yasm \
    curl \
    xz-utils \
    ca-certificates \
    git \
    make
fi

SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}"
SDKMANAGER="$(find "$SDK_ROOT/cmdline-tools" -name sdkmanager -type f 2>/dev/null | sort -V | tail -n 1)"
if [ -z "$SDKMANAGER" ]; then
  SDKMANAGER="$(command -v sdkmanager || true)"
fi

if [ -z "$SDKMANAGER" ]; then
  echo "ERROR: sdkmanager not found under $SDK_ROOT"
  exit 1
fi

NDK_VERSION="${NDK_VERSION:-26.3.11579264}"
CMAKE_VERSION="${CMAKE_VERSION:-3.22.1}"

echo "=== Installing Android SDK NDK ($NDK_VERSION) & CMake ($CMAKE_VERSION) ==="
yes | "$SDKMANAGER" --licenses >/dev/null 2>&1 || true
"$SDKMANAGER" "platform-tools" "ndk;${NDK_VERSION}" "cmake;${CMAKE_VERSION}"
"$SDKMANAGER" "platforms;android-37" || "$SDKMANAGER" "platforms;android-36" || true

NDK_DIR="${SDK_ROOT}/ndk/${NDK_VERSION}"
if [ ! -d "$NDK_DIR" ]; then
  NDK_DIR="$(find "${SDK_ROOT}/ndk" -maxdepth 1 -mindepth 1 -type d | sort -V | tail -n 1)"
fi

if [ ! -d "$NDK_DIR" ]; then
  echo "ERROR: Android NDK directory not found under ${SDK_ROOT}/ndk"
  exit 1
fi

echo "Resolved ANDROID_NDK_HOME=${NDK_DIR}"
if [ -n "${GITHUB_ENV:-}" ]; then
  echo "ANDROID_HOME=${SDK_ROOT}" >> "$GITHUB_ENV"
  echo "ANDROID_SDK_ROOT=${SDK_ROOT}" >> "$GITHUB_ENV"
  echo "ANDROID_NDK_HOME=${NDK_DIR}" >> "$GITHUB_ENV"
  echo "ENABLE_NATIVE_BUILD=true" >> "$GITHUB_ENV"
fi
export ANDROID_NDK_HOME="$NDK_DIR"
export ENABLE_NATIVE_BUILD=true
