#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/../.." && pwd)"
SRC_CACHE="${ROOT_DIR}/.native_build_src"
LICENSES_DIR="${ROOT_DIR}/THIRD_PARTY_LICENSES"

mkdir -p "$SRC_CACHE" "$LICENSES_DIR"

FFMPEG_VERSION="${FFMPEG_VERSION:-6.1.2}"
FFMPEG_TAR="ffmpeg-${FFMPEG_VERSION}.tar.xz"
FFMPEG_URL="https://ffmpeg.org/releases/${FFMPEG_TAR}"
FFMPEG_DIR="${SRC_CACHE}/ffmpeg-${FFMPEG_VERSION}"

if [ ! -d "$FFMPEG_DIR" ]; then
  echo "=== Downloading FFmpeg ${FFMPEG_VERSION} ==="
  curl -fsSL -o "${SRC_CACHE}/${FFMPEG_TAR}" "$FFMPEG_URL"
  tar -xf "${SRC_CACHE}/${FFMPEG_TAR}" -C "$SRC_CACHE"
fi

# Preserve FFmpeg license notice
cp -f "${FFMPEG_DIR}/COPYING.LGPLv2.1" "${LICENSES_DIR}/FFMPEG_COPYING.LGPLv2.1.txt" || true

# Fetch pinned upstream dvdauthor and dvda-author sources for reference & license preservation
DVDAUTHOR_DIR="${SRC_CACHE}/dvdauthor"
if [ ! -d "$DVDAUTHOR_DIR" ]; then
  echo "=== Cloning upstream dvdauthor ==="
  git clone --depth 1 https://github.com/ldo/dvdauthor.git "$DVDAUTHOR_DIR" || true
fi
if [ -f "${DVDAUTHOR_DIR}/COPYING" ]; then
  cp -f "${DVDAUTHOR_DIR}/COPYING" "${LICENSES_DIR}/DVDAUTHOR_COPYING.txt"
fi

DVDA_DIR="${SRC_CACHE}/dvda-author"
if [ ! -d "$DVDA_DIR" ]; then
  echo "=== Cloning upstream dvda-author ==="
  git clone --depth 1 https://github.com/fabnicol/dvda-author.git "$DVDA_DIR" || true
fi
if [ -f "${DVDA_DIR}/COPYING" ]; then
  cp -f "${DVDA_DIR}/COPYING" "${LICENSES_DIR}/DVDA_AUTHOR_COPYING.txt"
fi

echo "Upstream sources ready in ${SRC_CACHE}"
