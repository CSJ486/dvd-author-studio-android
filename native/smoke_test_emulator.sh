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
for enc in mpeg2video ac3 mp2 pcm_dvd dca flac mlp png; do
  echo "$ENCODERS" | grep -E "[[:space:]]${enc}[[:space:]]"
done
DEVICES="$(adb shell "/data/local/tmp/dvdtools/libffmpeg.so -hide_banner -devices" | tr -d '\r')"
echo "$DEVICES" | grep -E "[[:space:]]lavfi([[:space:]]|$)"
MUXERS="$(adb shell "/data/local/tmp/dvdtools/libffmpeg.so -hide_banner -muxers" | tr -d '\r')"
echo "$MUXERS" | grep -E "[[:space:]]dvd([[:space:]]|$)"
echo "$MUXERS" | grep -E "[[:space:]]mlp([[:space:]]|$)"
FILTERS="$(adb shell "/data/local/tmp/dvdtools/libffmpeg.so -hide_banner -filters" | tr -d '\r')"
for flt in scale bwdif tinterlace setfield aresample surround; do
  echo "$FILTERS" | grep -E "[[:space:]]${flt}[[:space:]]"
done
adb shell "/data/local/tmp/dvdtools/libffprobe.so -version" | tr -d '\r' | grep -i "ffprobe"
DVDAUTHOR_HELP="$(adb shell "/data/local/tmp/dvdtools/libdvdauthor.so -h 2>&1 || true" | tr -d '\r')"
printf '%s\n' "$DVDAUTHOR_HELP" | grep -i "dvdauthor" >/dev/null
echo "dvdauthor: OK"
SPUMUX_HELP="$(adb shell "/data/local/tmp/dvdtools/libspumux.so -h 2>&1 || true" | tr -d '\r')"
printf '%s\n' "$SPUMUX_HELP" | grep -i "spumux" >/dev/null
echo "spumux: OK"
DVDA_HELP="$(adb shell "/data/local/tmp/dvdtools/libdvda_author.so -h 2>&1 || true" | tr -d '\r')"
printf '%s\n' "$DVDA_HELP" | grep -i "dvda-author" >/dev/null
echo "dvda-author: OK"
MKISOFS_VER="$(adb shell "/data/local/tmp/dvdtools/libmkisofs.so -version 2>&1 || true" | tr -d '\r')"
printf '%s\n' "$MKISOFS_VER" | grep -i "mkisofs" >/dev/null
echo "mkisofs: OK"
MKISOFS_HELP="$(adb shell "/data/local/tmp/dvdtools/libmkisofs.so -help 2>&1 || true" | tr -d '\r')"
printf '%s\n' "$MKISOFS_HELP" | grep -- "-dvd-video" >/dev/null
printf '%s\n' "$MKISOFS_HELP" | grep -- "-dvd-audio" >/dev/null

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

echo "=== Verifying tinterlace=6, 5.1 surround upmix (AC-3 / DCA / MLP) on emulator ==="
adb shell "/data/local/tmp/dvdtools/libffmpeg.so -y -f lavfi -i testsrc=duration=0.2:size=720x480:rate=25 -vf scale=720:480,tinterlace=6,setfield=tff -c:v mpeg2video -b:v 2000k -pix_fmt yuv420p -f mpeg2video /data/local/tmp/dvdtest/tff_test.m2v"
adb shell "test -s /data/local/tmp/dvdtest/tff_test.m2v"
adb shell "/data/local/tmp/dvdtools/libffmpeg.so -y -f lavfi -i anullsrc=channel_layout=stereo:sample_rate=48000 -t 0.2 -af surround=chl_out=5.1 -c:a ac3 -b:a 384k -ar 48000 -ac 6 -f ac3 /data/local/tmp/dvdtest/ac3_51.ac3"
adb shell "test -s /data/local/tmp/dvdtest/ac3_51.ac3"
adb shell "/data/local/tmp/dvdtools/libffmpeg.so -y -f lavfi -i anullsrc=channel_layout=stereo:sample_rate=48000 -t 0.2 -af surround=chl_out=5.1 -c:a dca -strict -2 -b:a 768k -ar 48000 -ac 6 -f dts /data/local/tmp/dvdtest/dca_51.dts"
adb shell "test -s /data/local/tmp/dvdtest/dca_51.dts"
adb shell "/data/local/tmp/dvdtools/libffmpeg.so -y -f lavfi -i anullsrc=channel_layout=stereo:sample_rate=96000 -t 0.2 -af 'surround=chl_out=5.1,aresample=96000,aformat=sample_fmts=s32p:channel_layouts=5.1' -c:a mlp -strict -2 -sample_fmt s32p -ar 96000 -max_interval 6 -bits_per_raw_sample 24 -f mlp /data/local/tmp/dvdtest/test.mlp"
adb shell "test -s /data/local/tmp/dvdtest/test.mlp"

adb shell "rm -rf /data/local/tmp/dvdtest"
echo "=== All 6 native CLI tools + end-to-end DVD-Video ISO, tinterlace=6, AC-3/DCA/MLP 5.1 surround passed on Android API 30 ==="

