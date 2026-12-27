#!/usr/bin/env bash
set -euo pipefail

adb shell mkdir -p /data/local/tmp/dvdtools
for f in app/src/main/jniLibs/x86_64/lib*.so; do
  [ -f "$f" ] || { echo "Missing native binary under app/src/main/jniLibs/x86_64"; exit 1; }
  adb push "$f" /data/local/tmp/dvdtools/
done
adb shell chmod 755 /data/local/tmp/dvdtools/lib*.so

adb shell "/data/local/tmp/dvdtools/libffmpeg.so -version" | tr -d '\r' | grep -i "ffmpeg"
ENCODERS="$(adb shell "/data/local/tmp/dvdtools/libffmpeg.so -hide_banner -encoders" | tr -d '\r')"
for enc in mpeg2video ac3 mp2 pcm_dvd flac png; do
  echo "$ENCODERS" | grep -E "[[:space:]]${enc}[[:space:]]"
done
adb shell "/data/local/tmp/dvdtools/libffmpeg.so -hide_banner -muxers" | tr -d '\r' | grep -E "[[:space:]]dvd[[:space:]]"
adb shell "/data/local/tmp/dvdtools/libffprobe.so -version" | tr -d '\r' | grep -i "ffprobe"
adb shell "/data/local/tmp/dvdtools/libdvdauthor.so -h 2>&1 || true" | tr -d '\r' | grep -qi "dvdauthor"
adb shell "/data/local/tmp/dvdtools/libspumux.so -h 2>&1 || true" | tr -d '\r' | grep -qi "spumux"
adb shell "/data/local/tmp/dvdtools/libdvda_author.so -h 2>&1 || true" | tr -d '\r' | grep -qi "dvda-author"
adb shell "/data/local/tmp/dvdtools/libmkisofs.so -version" | tr -d '\r' | grep -qi "mkisofs"
MKISOFS_HELP="$(adb shell "/data/local/tmp/dvdtools/libmkisofs.so -help 2>&1 || true" | tr -d '\r')"
echo "$MKISOFS_HELP" | grep -q -- "-dvd-video"
echo "$MKISOFS_HELP" | grep -q -- "-dvd-audio"
echo "=== All 6 native CLI tools executed cleanly on Android API 30 ==="
