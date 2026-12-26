#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/../.." && pwd)"

chmod +x "${SCRIPT_DIR}"/*.sh

# 1. Install NDK, CMake, and Ubuntu cross-compile tools
source "${SCRIPT_DIR}/setup_ndk_and_deps.sh"

# 2. Fetch pinned FFmpeg, dvdauthor, and dvda-author sources + licenses
bash "${SCRIPT_DIR}/fetch_upstream_sources.sh"

# 3. Cross-compile FFmpeg shared libraries (arm64-v8a & armeabi-v7a)
bash "${SCRIPT_DIR}/build_ffmpeg_android.sh"

# 4. Verify required FFmpeg shared libraries exist before Gradle CMake build
for ABI in arm64-v8a armeabi-v7a; do
  for LIB in libavcodec.so libavformat.so libavutil.so libavfilter.so libswscale.so libswresample.so; do
    TARGET_SO="${ROOT_DIR}/app/src/main/jniLibs/${ABI}/${LIB}"
    if [ ! -f "$TARGET_SO" ]; then
      echo "ERROR: Missing native FFmpeg library: ${TARGET_SO}"
      exit 1
    fi
  done
done

echo "=== All native FFmpeg libraries verified for arm64-v8a and armeabi-v7a ==="
