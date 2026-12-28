#include "dvdcore.hpp"

#include <algorithm>
#include <cassert>
#include <iostream>
#include <vector>

using namespace dvdcore;

static bool containsPair(const std::vector<std::string>& args, const std::string& a, const std::string& b) {
    for (size_t i = 0; i + 1 < args.size(); ++i) {
        if (args[i] == a && args[i + 1] == b) return true;
    }
    return false;
}

int main() {
    // 1. Capacity & Bitrate calculator
    const auto capOk = calculateCapacity(DiscCapacity::DVD_5, 0, 3600.0, 224, 0, 0, 0);
    assert(capOk.fitsOnDisc);
    assert(capOk.recommendedVideoKbps >= 6000 && capOk.recommendedVideoKbps <= 9000);

    const auto capTight = calculateCapacity(DiscCapacity::DVD_5, 0, 14400.0, 384, 0, 0, 0);
    assert(capTight.recommendedVideoKbps >= 1500 && capTight.recommendedVideoKbps < 3500);

    // 2. DVD-Audio >9.6 Mbps hard block
    const auto badAudio = checkAudioCompliance(AudioComplianceInput{1, 1, 96000, 24, 6});
    assert(!badAudio.valid);
    assert(badAudio.hardBlocked);
    assert(calculateLpcmBitrateBps(96000, 24, 6) == 13824000LL);

    const auto goodAudio = checkAudioCompliance(AudioComplianceInput{1, 1, 96000, 24, 2});
    assert(goodAudio.valid);
    assert(!goodAudio.hardBlocked);
    assert(calculateLpcmBitrateBps(96000, 24, 2) == 4608000LL);

    // MLP 96 kHz 20-bit & 6-channel (allowed under MLP, while >9.6 Mbps LPCM warns)
    const auto mlpSurround = checkAudioCompliance(AudioComplianceInput{1, 1, 96000, 24, 6, DvdaAudioCodec::MLP});
    assert(mlpSurround.valid);
    assert(!mlpSurround.hardBlocked);
    assert(!mlpSurround.warnings.empty());

    const auto mlp20Bit = checkAudioCompliance(AudioComplianceInput{1, 1, 192000, 20, 2, DvdaAudioCodec::MLP});
    assert(mlp20Bit.valid);
    assert(!mlp20Bit.hardBlocked);

    // 192 kHz 6-channel blocked even for MLP
    const auto mlpBad192Surround = checkAudioCompliance(AudioComplianceInput{1, 1, 192000, 24, 6, DvdaAudioCodec::MLP});
    assert(!mlpBad192Surround.valid);
    assert(mlpBad192Surround.hardBlocked);

    // 3. Chapters normalization & force_key_frames
    const auto raw = std::vector<ChapterMarker>{
        {300100, "Scene 2"},
        {120000, "Intro"},
        {120200, "Duplicate"}
    };
    const auto norm = normalizeChapters(raw, 600000);
    assert(norm.size() == 3);
    assert(buildChaptersCsv(norm) == "00:00:00.000,00:02:00.000,00:05:00.100");
    assert(buildForceKeyFramesExpr(norm) == "120.000,300.100");

    // 4. Transcode presets (DVD-Video, LPCM 16-bit, remux, PAL speedup, DVD-Audio WAV & MLP)
    TranscodePresetInput tr;
    tr.inputPath = "/tmp/in.mp4";
    tr.outputPath = "/tmp/out.mpg";
    tr.standard = TvStandard::PAL;
    tr.palSpeedup4Pct = true;
    tr.chaptersCommaSeparated = "120.000";
    const auto palArgs = buildVideoTranscodeArgs(tr);
    assert(containsPair(palArgs, "-target", "pal-dvd"));
    assert(containsPair(palArgs, "-c:v", "mpeg2video"));
    assert(containsPair(palArgs, "-force_key_frames", "120.000"));
    assert(containsPair(palArgs, "-af", "atempo=1.0427083,aresample=48000"));

    TranscodePresetInput lpcmTr;
    lpcmTr.inputPath = "/tmp/in.mp4";
    lpcmTr.outputPath = "/tmp/out.mpg";
    lpcmTr.audioCodec = VideoAudioCodec::LPCM;
    lpcmTr.audioChannels = 2;
    const auto lpcmArgs = buildVideoTranscodeArgs(lpcmTr);
    assert(containsPair(lpcmArgs, "-c:a", "pcm_dvd"));
    assert(containsPair(lpcmArgs, "-sample_fmt", "s16"));

    // palSpeedup4Pct must block remux even when remuxCopy is requested
    tr.remuxCopy = true;
    const auto palNoRemuxArgs = buildVideoTranscodeArgs(tr);
    assert(!containsPair(palNoRemuxArgs, "-c", "copy"));
    assert(containsPair(palNoRemuxArgs, "-c:v", "mpeg2video"));

    // Clean progressive FULL_D1 PAD input allows remux copy
    TranscodePresetInput cleanRemux;
    cleanRemux.inputPath = "/tmp/dvd_ok.mpg";
    cleanRemux.outputPath = "/tmp/remux_out.mpg";
    cleanRemux.standard = TvStandard::PAL;
    cleanRemux.remuxCopy = true;
    const auto remuxArgs = buildVideoTranscodeArgs(cleanRemux);
    assert(containsPair(remuxArgs, "-c", "copy"));
    assert(containsPair(remuxArgs, "-f", "dvd"));

    // TFF with double frame rate (59.94 fps) -> interleave_top
    TranscodePresetInput tffDouble;
    tffDouble.inputPath = "/tmp/60p.mp4";
    tffDouble.outputPath = "/tmp/out_tff.mpg";
    tffDouble.standard = TvStandard::NTSC;
    tffDouble.sourceFps = 59.94;
    tffDouble.scanMode = ScanMode::INTERLACED_TFF;
    const auto tffDoubleArgs = buildVideoTranscodeArgs(tffDouble);
    assert(containsPair(tffDoubleArgs, "-flags", "+ilme+ildct"));
    assert(containsPair(tffDoubleArgs, "-top", "1"));
    bool hasInterleaveTop = false;
    for (const auto& a : tffDoubleArgs) {
        if (a.find("tinterlace=mode=interleave_top") != std::string::npos) hasInterleaveTop = true;
    }
    assert(hasInterleaveTop);

    // BFF with double frame rate (50 fps) -> interleave_bottom
    TranscodePresetInput bffDouble;
    bffDouble.inputPath = "/tmp/50p.mp4";
    bffDouble.outputPath = "/tmp/out_bff.mpg";
    bffDouble.standard = TvStandard::PAL;
    bffDouble.sourceFps = 50.0;
    bffDouble.scanMode = ScanMode::INTERLACED_BFF;
    const auto bffDoubleArgs = buildVideoTranscodeArgs(bffDouble);
    assert(containsPair(bffDoubleArgs, "-top", "0"));
    bool hasInterleaveBottom = false;
    for (const auto& a : bffDoubleArgs) {
        if (a.find("tinterlace=mode=interleave_bottom") != std::string::npos) hasInterleaveBottom = true;
    }
    assert(hasInterleaveBottom);

    // Low frame rate (29.97 fps) explicit TFF -> inserts fps=60000/1001 before interleave_top (never silently substitutes tinterlace=6)
    TranscodePresetInput lowFpsTff;
    lowFpsTff.inputPath = "/tmp/29_97p.mp4";
    lowFpsTff.outputPath = "/tmp/out_low.mpg";
    lowFpsTff.standard = TvStandard::NTSC;
    lowFpsTff.sourceFps = 29.97;
    lowFpsTff.scanMode = ScanMode::INTERLACED_TFF;
    const auto lowFpsArgs = buildVideoTranscodeArgs(lowFpsTff);
    bool hasExplicitLowTff = false;
    for (const auto& a : lowFpsArgs) {
        if (a.find("fps=60000/1001,tinterlace=mode=interleave_top") != std::string::npos) hasExplicitLowTff = true;
        assert(a.find("tinterlace=6") == std::string::npos);
    }
    assert(hasExplicitLowTff);

    // Explicit Double Frame Rate mode (INTERLACEX2) -> tinterlace=6,setfield=tff
    TranscodePresetInput x2Mode;
    x2Mode.inputPath = "/tmp/25p.mp4";
    x2Mode.outputPath = "/tmp/out_x2.mpg";
    x2Mode.standard = TvStandard::PAL;
    x2Mode.sourceFps = 25.0;
    x2Mode.scanMode = ScanMode::INTERLACEX2;
    const auto x2Args = buildVideoTranscodeArgs(x2Mode);
    bool hasTinterlace6 = false;
    for (const auto& a : x2Args) {
        if (a.find("tinterlace=6,setfield=tff") != std::string::npos) hasTinterlace6 = true;
    }
    assert(hasTinterlace6);
    assert(containsPair(x2Args, "-top", "1"));

    const auto wavArgs = buildDvdaWavConvertArgs("/tmp/in.flac", "/tmp/out.wav", 96000, 24, 2);
    assert(containsPair(wavArgs, "-c:a", "pcm_s24le"));
    assert(containsPair(wavArgs, "-ar", "96000"));
    assert(containsPair(wavArgs, "-flags", "+bitexact"));

    const auto mlpArgs = buildDvdaMlpEncodeArgs("/tmp/in.flac", "/tmp/out.mlp", 96000, 20, 6, 6, true);
    assert(containsPair(mlpArgs, "-c:a", "mlp"));
    assert(containsPair(mlpArgs, "-max_interval", "6"));
    assert(containsPair(mlpArgs, "-bits_per_raw_sample", "20"));
    assert(containsPair(mlpArgs, "-f", "mlp"));
    bool has51Back = false;
    bool hasPreprocess = false;
    for (const auto& a : mlpArgs) {
        if (a.find("channel_layouts=5.1") != std::string::npos) has51Back = true;
        if (a.find("highpass=f=18") != std::string::npos) hasPreprocess = true;
    }
    assert(has51Back);
    assert(hasPreprocess);

    // 4b. Surround 5.1 upmix from mono/stereo on AC-3, DCA/DTS, and MLP
    TranscodePresetInput ac3Upmix;
    ac3Upmix.inputPath = "/tmp/stereo.mp4";
    ac3Upmix.outputPath = "/tmp/ac3_51.mpg";
    ac3Upmix.audioCodec = VideoAudioCodec::AC3;
    ac3Upmix.audioKbps = 384;
    ac3Upmix.audioChannels = 6;
    ac3Upmix.sourceAudioChannels = 2;
    const auto ac3UpmixArgs = buildVideoTranscodeArgs(ac3Upmix);
    assert(containsPair(ac3UpmixArgs, "-af", "surround=chl_out=5.1"));
    assert(containsPair(ac3UpmixArgs, "-c:a", "ac3"));
    assert(containsPair(ac3UpmixArgs, "-ac", "6"));

    TranscodePresetInput dcaUpmix;
    dcaUpmix.inputPath = "/tmp/mono.mp4";
    dcaUpmix.outputPath = "/tmp/dca_51.mpg";
    dcaUpmix.audioCodec = VideoAudioCodec::DCA;
    dcaUpmix.audioKbps = 768;
    dcaUpmix.audioChannels = 6;
    dcaUpmix.sourceAudioChannels = 1;
    const auto dcaUpmixArgs = buildVideoTranscodeArgs(dcaUpmix);
    assert(containsPair(dcaUpmixArgs, "-c:a", "dca"));
    assert(containsPair(dcaUpmixArgs, "-strict", "-2"));
    assert(containsPair(dcaUpmixArgs, "-b:a", "768k"));
    assert(containsPair(dcaUpmixArgs, "-af", "surround=chl_out=5.1"));

    // Native 5.1 source should NOT apply surround upmix filter
    TranscodePresetInput ac3Native51 = ac3Upmix;
    ac3Native51.sourceAudioChannels = 6;
    const auto ac3Native51Args = buildVideoTranscodeArgs(ac3Native51);
    assert(!containsPair(ac3Native51Args, "-af", "surround=chl_out=5.1"));

    bool mlpHasSurround = false;
    for (const auto& a : mlpArgs) {
        if (a.find("surround=chl_out=5.1") != std::string::npos) mlpHasSurround = true;
    }
    assert(mlpHasSurround);

    const auto mlpNative51Args = buildDvdaMlpEncodeArgs("/tmp/in51.flac", "/tmp/out51.mlp", 96000, 24, 6, 6, false, 6);
    bool mlpNativeHasSurround = false;
    for (const auto& a : mlpNative51Args) {
        if (a.find("surround=chl_out=5.1") != std::string::npos) mlpNativeHasSurround = true;
    }
    assert(!mlpNativeHasSurround);

    // 5. XML escaping & dvdauthor / spumux generation
    DvdAuthorXmlInput xmlIn;
    xmlIn.destDir = "/tmp/out&dir";
    xmlIn.menuMpgPath = "/tmp/menu.mpg";
    xmlIn.menuButtons.push_back(MenuButtonSpec{"b1", 1, 100, 100, 300, 160});
    xmlIn.titles.push_back(TitleXmlSpec{"/tmp/t1.mpg", "00:00:00.000", {"en"}, {}, {"es"}});
    const auto dvdXml = generateDvdAuthorXml(xmlIn);
    assert(dvdXml.find("out&amp;dir") != std::string::npos);
    assert(dvdXml.find("<button name=\"b1\">jump title 1;</button>") != std::string::npos);
    assert(dvdXml.find("<subpicture lang=\"es\"/>") != std::string::npos);

    DvdAuthorXmlInput dtsXmlIn = xmlIn;
    dtsXmlIn.audioCodec = VideoAudioCodec::DCA;
    const auto dtsXml = generateDvdAuthorXml(dtsXmlIn);
    assert(dtsXml.find("<audio format=\"dts\" lang=\"en\"/>") != std::string::npos);

    const auto spuXml = generateMenuSpumuxXml(TvStandard::NTSC, "/tmp/hi.png", "/tmp/sel.png", xmlIn.menuButtons);
    assert(spuXml.find("<subpictures format=\"NTSC\">") != std::string::npos);
    assert(spuXml.find("autooutline") == std::string::npos);
    assert(spuXml.find("<button name=\"b1\"") != std::string::npos);
    assert(spuXml.find("x1=\"300\"") != std::string::npos);

    // 6. Video Fit Modes (PAD, COVER, STRETCH) for NTSC/PAL x 16:9/4:3
    const auto ntsc169Pad = buildVideoFitFilter(TvStandard::NTSC, AspectRatio::RATIO_16_9, VideoFitMode::PAD);
    assert(ntsc169Pad.find("pad=720:480") != std::string::npos);
    assert(ntsc169Pad.find("setsar=32/27") != std::string::npos);

    const auto ntsc43Cover = buildVideoFitFilter(TvStandard::NTSC, AspectRatio::RATIO_4_3, VideoFitMode::COVER);
    assert(ntsc43Cover.find("crop=720:480") != std::string::npos);
    assert(ntsc43Cover.find("setsar=8/9") != std::string::npos);

    const auto pal169Stretch = buildVideoFitFilter(TvStandard::PAL, AspectRatio::RATIO_16_9, VideoFitMode::STRETCH);
    assert(pal169Stretch.find("scale=720:576") != std::string::npos);
    assert(pal169Stretch.find("pad=") == std::string::npos);
    assert(pal169Stretch.find("crop=") == std::string::npos);
    assert(pal169Stretch.find("setsar=64/45") != std::string::npos);

    const auto pal43Pad = buildVideoFitFilter(TvStandard::PAL, AspectRatio::RATIO_4_3, VideoFitMode::PAD);
    assert(pal43Pad.find("setsar=16/15") != std::string::npos);

    // 7. Multi-audio transcoding args
    TranscodePresetInput multiIn;
    multiIn.inputPath = "/tmp/multi.mkv";
    multiIn.outputPath = "/tmp/multi.mpg";
    multiIn.standard = TvStandard::NTSC;
    multiIn.aspect = AspectRatio::RATIO_16_9;
    multiIn.fitMode = VideoFitMode::COVER;
    multiIn.audioStreams.push_back(AudioStreamPreset{0, VideoAudioCodec::AC3, 384, 6, 2, 48000, 0});
    multiIn.audioStreams.push_back(AudioStreamPreset{2, VideoAudioCodec::DCA, 768, 2, 2, 48000, 250});
    const auto multiArgs = buildVideoTranscodeArgs(multiIn);
    assert(containsPair(multiArgs, "-map", "0:v:0"));
    assert(containsPair(multiArgs, "-map", "0:a:0"));
    assert(containsPair(multiArgs, "-map", "0:a:2"));
    assert(containsPair(multiArgs, "-c:a:0", "ac3"));
    assert(containsPair(multiArgs, "-c:a:1", "dca"));
    assert(containsPair(multiArgs, "-strict", "-2"));
    assert(containsPair(multiArgs, "-b:a:0", "384k"));
    assert(containsPair(multiArgs, "-b:a:1", "768k"));
    assert(containsPair(multiArgs, "-filter:a:0", "surround=chl_out=5.1"));
    assert(containsPair(multiArgs, "-filter:a:1", "adelay=250:all=1,aresample=48000"));

    // 8. Per-stream audio codecs, empty lang omission, and forced subtitles
    DvdAuthorXmlInput multiXmlIn;
    multiXmlIn.destDir = "/tmp/disc_multi";
    TitleXmlSpec multiTitle;
    multiTitle.vobPath = "/tmp/multi.mpg";
    multiTitle.chapters = "00:00:00.000";
    multiTitle.audioLangs = {"en", ""};
    multiTitle.audioCodecs = {VideoAudioCodec::AC3, VideoAudioCodec::DCA};
    multiTitle.subLangs = {"id", ""};
    multiXmlIn.titles.push_back(multiTitle);
    const auto multiXml = generateDvdAuthorXml(multiXmlIn);
    assert(multiXml.find("<audio format=\"ac3\" lang=\"en\"/>") != std::string::npos);
    assert(multiXml.find("<audio format=\"dts\"/>") != std::string::npos);
    assert(multiXml.find("<subpicture lang=\"id\"/>") != std::string::npos);
    assert(multiXml.find("<subpicture/>") != std::string::npos);

    std::vector<SpuSubtitleFrame> spuFrames;
    spuFrames.push_back(SpuSubtitleFrame{1000, 3000, "/tmp/f1.png", true});
    const auto subSpuXml = generateSubtitleSpumuxXml(TvStandard::PAL, spuFrames);
    assert(subSpuXml.find("force=\"yes\"") != std::string::npos);

    // 9. Resolution profiles (720/704/352/SIF) exact SAR & DAR
    const auto d1704Pal169 = buildVideoFitFilter(TvStandard::PAL, AspectRatio::RATIO_16_9, VideoFitMode::PAD, ResolutionProfile::D1_704);
    assert(d1704Pal169.find("pad=704:576") != std::string::npos);
    assert(d1704Pal169.find("setsar=16/11") != std::string::npos);
    assert(d1704Pal169.find("setdar=16/9") != std::string::npos);

    const auto halfD1Ntsc43 = buildVideoFitFilter(TvStandard::NTSC, AspectRatio::RATIO_4_3, VideoFitMode::COVER, ResolutionProfile::HALF_D1);
    assert(halfD1Ntsc43.find("crop=352:480") != std::string::npos);
    assert(halfD1Ntsc43.find("setsar=20/11") != std::string::npos);
    assert(halfD1Ntsc43.find("setdar=4/3") != std::string::npos);

    const auto sifPal43 = buildVideoFitFilter(TvStandard::PAL, AspectRatio::RATIO_4_3, VideoFitMode::STRETCH, ResolutionProfile::SIF);
    assert(sifPal43.find("scale=352:288") != std::string::npos);
    assert(sifPal43.find("setsar=12/11") != std::string::npos);
    assert(sifPal43.find("setdar=4/3") != std::string::npos);

    // 10. CBR vs VBR bitrate bounds, 2-pass encoding, and loudnorm
    TranscodePresetInput cbrIn;
    cbrIn.inputPath = "/tmp/in.mp4";
    cbrIn.outputPath = "/tmp/cbr.mpg";
    cbrIn.rateControl = RateControlMode::CBR;
    cbrIn.videoKbps = 5000;
    cbrIn.minBitrateKbps = 2000;
    cbrIn.maxBitrateKbps = 9000;
    cbrIn.bufsizeKbps = 1835;
    cbrIn.passNumber = 1; // CBR ignores 2-pass
    cbrIn.audioNormalize = true;
    const auto cbrArgs = buildVideoTranscodeArgs(cbrIn);
    assert(containsPair(cbrArgs, "-b:v", "5000k"));
    assert(containsPair(cbrArgs, "-minrate", "5000k"));
    assert(containsPair(cbrArgs, "-maxrate", "5000k"));
    assert(containsPair(cbrArgs, "-bufsize", "1835k"));
    assert(std::find(cbrArgs.begin(), cbrArgs.end(), "-pass") == cbrArgs.end());
    bool hasLoudnorm = false;
    for (const auto& a : cbrArgs) {
        if (a.find("loudnorm=I=-16:TP=-1.5:LRA=11") != std::string::npos) hasLoudnorm = true;
    }
    assert(hasLoudnorm);

    TranscodePresetInput vbrP1;
    vbrP1.inputPath = "/tmp/in.mp4";
    vbrP1.outputPath = "/tmp/vbr.mpg";
    vbrP1.rateControl = RateControlMode::VBR;
    vbrP1.videoKbps = 4800;
    vbrP1.minBitrateKbps = 1800;
    vbrP1.maxBitrateKbps = 8500;
    vbrP1.bufsizeKbps = 1835;
    vbrP1.passNumber = 1;
    vbrP1.passLogPrefix = "/tmp/p/ffmpeg2pass";
    const auto p1Args = buildVideoTranscodeArgs(vbrP1);
    assert(containsPair(p1Args, "-pass", "1"));
    assert(containsPair(p1Args, "-passlogfile", "/tmp/p/ffmpeg2pass"));
    assert(containsPair(p1Args, "-minrate", "1800k"));
    assert(containsPair(p1Args, "-maxrate", "8500k"));
    assert(containsPair(p1Args, "-f", "null"));
    assert(std::find(p1Args.begin(), p1Args.end(), "-an") != p1Args.end());
    assert(p1Args.back() == "/dev/null");

    TranscodePresetInput vbrP2 = vbrP1;
    vbrP2.passNumber = 2;
    const auto p2Args = buildVideoTranscodeArgs(vbrP2);
    assert(containsPair(p2Args, "-pass", "2"));
    assert(containsPair(p2Args, "-passlogfile", "/tmp/p/ffmpeg2pass"));
    assert(containsPair(p2Args, "-f", "dvd"));
    assert(p2Args.back() == "/tmp/vbr.mpg");

    std::cout << "All libdvdcore C++17 unit tests passed." << std::endl;
    return 0;
}
