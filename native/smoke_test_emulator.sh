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

echo "=== Running end-to-end DVD-Video authoring + mkisofs smoke test ==="
adb shell "rm -rf /data/local/tmp/dvdtest && mkdir -p /data/local/tmp/dvdtest/disc"
adb shell "/data/local/tmp/dvdtools/libffmpeg.so -y -f lavfi -i testsrc=duration=1:size=720x480:rate=30000/1001 -f lavfi -i anullsrc=channel_layout=stereo:sample_rate=48000 -t 1 -target ntsc-dvd -c:v mpeg2video -b:v 4000k -aspect 16:9 -pix_fmt yuv420p -c:a ac3 -b:a 192k -ar 48000 -ac 2 -f dvd /data/local/tmp/dvdtest/title.mpg"
adb shell "cat <<'EOF' > /data/local/tmp/dvdtest/dvdauthor.xml
<dvdauthor dest=\"/data/local/tmp/dvdtest/disc\">
  <vmgm>
    <fpc>jump title 1;</fpc>
  </vmgm>
  <titleset>
    <titles>
      <video format=\"ntsc\" aspect=\"16:9\"/>
      <audio format=\"ac3\" lang=\"en\"/>
      <pgc>
        <vob file=\"/data/local/tmp/dvdtest/title.mpg\" chapters=\"00:00:00.000\"/>
        <post>exit;</post>
      </pgc>
    </titles>
  </titleset>
</dvdauthor>
EOF"
adb shell "VIDEO_FORMAT=NTSC /data/local/tmp/dvdtools/libdvdauthor.so -x /data/local/tmp/dvdtest/dvdauthor.xml"
adb shell "ls -la /data/local/tmp/dvdtest/disc/VIDEO_TS"
adb shell "test -s /data/local/tmp/dvdtest/disc/VIDEO_TS/VIDEO_TS.IFO && test -s /data/local/tmp/dvdtest/disc/VIDEO_TS/VIDEO_TS.BUP && test -s /data/local/tmp/dvdtest/disc/VIDEO_TS/VTS_01_0.IFO && test -s /data/local/tmp/dvdtest/disc/VIDEO_TS/VTS_01_1.VOB"
adb shell "mkdir -p /data/local/tmp/dvdtest/disc/AUDIO_TS"
adb shell "/data/local/tmp/dvdtools/libmkisofs.so -dvd-video -V TEST_DVD -o /data/local/tmp/dvdtest/test.iso /data/local/tmp/dvdtest/disc"
ISO_SIZE="$(adb shell "stat -c %s /data/local/tmp/dvdtest/test.iso" | tr -d '\r')"
echo "Smoke-test DVD-Video ISO size: ${ISO_SIZE} bytes"
test "${ISO_SIZE:-0}" -gt 32768
adb shell "rm -rf /data/local/tmp/dvdtest"
echo "=== All 6 native CLI tools + end-to-end DVD-Video ISO build passed on Android API 30 ==="

