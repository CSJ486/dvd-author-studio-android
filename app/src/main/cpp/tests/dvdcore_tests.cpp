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

    // 4. Transcode presets (DVD-Video, remux, PAL speedup, DVD-Audio WAV)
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

    tr.remuxCopy = true;
    const auto remuxArgs = buildVideoTranscodeArgs(tr);
    assert(containsPair(remuxArgs, "-c", "copy"));
    assert(containsPair(remuxArgs, "-f", "dvd"));

    const auto wavArgs = buildDvdaWavConvertArgs("/tmp/in.flac", "/tmp/out.wav", 96000, 24, 2);
    assert(containsPair(wavArgs, "-c:a", "pcm_s24le"));
    assert(containsPair(wavArgs, "-ar", "96000"));

    // 5. XML escaping & dvdauthor / spumux generation
    DvdAuthorXmlInput xmlIn;
    xmlIn.destDir = "/tmp/out&dir";
    xmlIn.menuMpgPath = "/tmp/menu.mpg";
    xmlIn.menuButtons.push_back(MenuButtonSpec{"b1", 1, 100, 100, 300, 160});
    xmlIn.titles.push_back(TitleXmlSpec{"/tmp/t1.mpg", "00:00:00.000", {"en"}, {"es"}});
    const auto dvdXml = generateDvdAuthorXml(xmlIn);
    assert(dvdXml.find("out&amp;dir") != std::string::npos);
    assert(dvdXml.find("<button name=\"b1\">jump title 1;</button>") != std::string::npos);
    assert(dvdXml.find("<subpicture lang=\"es\"/>") != std::string::npos);

    const auto spuXml = generateMenuSpumuxXml(TvStandard::NTSC, "/tmp/hi.png", "/tmp/sel.png", xmlIn.menuButtons);
    assert(spuXml.find("<subpictures format=\"NTSC\">") != std::string::npos);
    assert(spuXml.find("autooutline") == std::string::npos);
    assert(spuXml.find("<button name=\"b1\"") != std::string::npos);
    assert(spuXml.find("x1=\"300\"") != std::string::npos);

    std::cout << "All libdvdcore C++17 unit tests passed." << std::endl;
    return 0;
}
