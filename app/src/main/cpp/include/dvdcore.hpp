#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace dvdcore {

enum class TvStandard { NTSC = 0, PAL = 1 };
enum class AspectRatio { RATIO_16_9 = 0, RATIO_4_3 = 1 };
enum class DiscCapacity { DVD_5 = 0, DVD_9 = 1, CUSTOM = 2 };
enum class VideoAudioCodec { AC3 = 0, MP2 = 1, LPCM = 2, DCA = 3 };
enum class DvdaAudioCodec { LPCM = 0, MLP = 1 };
enum class ScanMode { PROGRESSIVE = 0, INTERLACED_TFF = 1, INTERLACED_BFF = 2, INTERLACEX2 = 3 };
enum class VideoFitMode { PAD = 0, COVER = 1, STRETCH = 2 };
enum class ResolutionProfile { FULL_D1 = 0, D1_704 = 1, HALF_D1 = 2, SIF = 3 };
enum class RateControlMode { VBR = 0, CBR = 1 };

struct AudioStreamPreset {
    int sourceStreamIndex = 0;
    VideoAudioCodec codec = VideoAudioCodec::AC3;
    int bitrateKbps = 224;
    int channels = 2;
    int sourceChannels = 2;
    int sampleRateHz = 48000;
    int delayMs = 0;
    std::string language = "en";
    bool isDefault = false;
};

struct CapacityResult {
    int64_t discBytes = 0;
    int64_t reservedOverheadBytes = 0;
    int64_t availableMediaBytes = 0;
    int64_t estimatedBytes = 0;
    int recommendedVideoKbps = 0;
    double fillRatio = 0.0;
    bool fitsOnDisc = true;
};

struct VideoComplianceInput {
    TvStandard standard = TvStandard::NTSC;
    int width = 720;
    int height = 480;
    double fps = 29.97;
    int videoKbps = 6000;
    VideoAudioCodec audioCodec = VideoAudioCodec::AC3;
    int audioSampleRateHz = 48000;
    int audioKbps = 224;
    int audioChannels = 2;
    int titleCount = 1;
    int audioTrackCount = 1;
    int subtitleTrackCount = 0;
    bool canRemuxDirectly = false;
};

struct AudioComplianceInput {
    int groupCount = 1;
    int maxTracksInGroup = 1;
    int sampleRateHz = 96000;
    int bitsPerSample = 24;
    int channels = 2;
    DvdaAudioCodec audioCodec = DvdaAudioCodec::LPCM;
};

struct ComplianceReport {
    bool valid = true;
    bool hardBlocked = false;
    std::vector<std::string> errors;
    std::vector<std::string> warnings;
};

struct ChapterMarker {
    int64_t millis = 0;
    std::string label;
};

struct TranscodePresetInput {
    std::string inputPath;
    std::string outputPath;
    TvStandard standard = TvStandard::NTSC;
    AspectRatio aspect = AspectRatio::RATIO_16_9;
    int videoKbps = 6000;
    VideoAudioCodec audioCodec = VideoAudioCodec::AC3;
    int audioKbps = 224;
    int audioChannels = 2;
    int sourceAudioChannels = 2;
    double sourceFps = 29.97;
    ScanMode scanMode = ScanMode::PROGRESSIVE;
    bool deinterlace = false;
    bool pulldown23976 = false;
    bool palSpeedup4Pct = false;
    bool remuxCopy = false;
    std::string chaptersCommaSeparated;
    VideoFitMode fitMode = VideoFitMode::PAD;
    ResolutionProfile resolutionProfile = ResolutionProfile::FULL_D1;
    RateControlMode rateControl = RateControlMode::VBR;
    int minBitrateKbps = 0;
    int maxBitrateKbps = 9000;
    int bufsizeKbps = 1835;
    int passNumber = 0;  // 0 = single-pass, 1 = pass 1 analysis, 2 = pass 2 final
    std::string passLogPrefix;
    bool audioNormalize = false;
    std::vector<AudioStreamPreset> audioStreams;
};

struct MenuButtonSpec {
    std::string name;
    int targetTitle = 1;
    int x0 = 0;
    int y0 = 0;
    int x1 = 0;
    int y1 = 0;
};

struct TitleXmlSpec {
    std::string vobPath;
    std::string chapters;
    std::vector<std::string> audioLangs;
    std::vector<VideoAudioCodec> audioCodecs;
    std::vector<std::string> subLangs;
};

struct DvdAuthorXmlInput {
    std::string destDir;
    TvStandard standard = TvStandard::NTSC;
    AspectRatio aspect = AspectRatio::RATIO_16_9;
    VideoAudioCodec audioCodec = VideoAudioCodec::AC3;
    std::string menuMpgPath;
    std::vector<MenuButtonSpec> menuButtons;
    std::vector<TitleXmlSpec> titles;
};

struct SpuSubtitleFrame {
    int64_t startMs = 0;
    int64_t endMs = 0;
    std::string pngPath;
    bool force = false;
};

// Capacity & bitrate calculator
int64_t getDiscBytes(DiscCapacity capacity, int64_t customBytes = 0);
CapacityResult calculateCapacity(
    DiscCapacity capacity,
    int64_t customBytes,
    double totalVideoSeconds,
    int audioKbps,
    int subtitleKbps,
    int64_t extraAudioZoneBytes,
    int manualVideoKbps = 0
);

// DVD-Video & DVD-Audio compliance validation
ComplianceReport checkVideoCompliance(const VideoComplianceInput& input);
int64_t calculateLpcmBitrateBps(int sampleRateHz, int bitsPerSample, int channels);
ComplianceReport checkAudioCompliance(const AudioComplianceInput& input);

// Chapter engine
std::string formatChapterTimestamp(int64_t millis);
int64_t parseChapterTimestamp(const std::string& text);
std::vector<ChapterMarker> normalizeChapters(const std::vector<ChapterMarker>& raw, int64_t durationMs);
std::vector<ChapterMarker> generateIntervalChapters(int64_t durationMs, int intervalSeconds);
std::string buildChaptersCsv(const std::vector<ChapterMarker>& markers);
std::string buildForceKeyFramesExpr(const std::vector<ChapterMarker>& markers);

// FFmpeg argument list builders
std::string buildVideoFitFilter(
    TvStandard standard,
    AspectRatio aspect,
    VideoFitMode fitMode,
    ResolutionProfile resolutionProfile = ResolutionProfile::FULL_D1
);
std::vector<std::string> buildVideoTranscodeArgs(const TranscodePresetInput& input);
std::vector<std::string> buildDvdaWavConvertArgs(
    const std::string& inputPath,
    const std::string& outputWavPath,
    int targetSampleRateHz,
    int targetBitsPerSample,
    int channels
);
std::vector<std::string> buildDvdaMlpEncodeArgs(
    const std::string& inputPath,
    const std::string& outputMlpPath,
    int targetSampleRateHz,
    int targetBitsPerSample,
    int channels,
    int restartIntervalFrames = 6,
    bool lossyPreprocessFallback = false,
    int sourceChannels = 2
);
std::vector<std::string> buildStandaloneConvertArgs(
    const std::string& presetId,
    const std::string& inputPath,
    const std::string& outputPath,
    TvStandard standard
);
std::vector<std::string> buildSlideshowConcatArgs(
    const std::string& concatListPath,
    const std::string& audioPath,
    const std::string& outputMpgPath,
    TvStandard standard,
    AspectRatio aspect,
    int videoKbps,
    double totalDurationSeconds
);

// XML builders
std::string xmlEscape(const std::string& s);
std::string generateDvdAuthorXml(const DvdAuthorXmlInput& input);
std::string generateMenuSpumuxXml(
    TvStandard standard,
    const std::string& highlightPngPath,
    const std::string& selectPngPath,
    const std::vector<MenuButtonSpec>& buttons
);
std::string generateSubtitleSpumuxXml(
    TvStandard standard,
    const std::vector<SpuSubtitleFrame>& frames
);

}  // namespace dvdcore
