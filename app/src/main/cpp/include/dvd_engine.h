#pragma once

#include <atomic>
#include <string>
#include <vector>

namespace dvdstudio {

struct MediaProbeResult {
    bool success = false;
    int64_t durationMs = 0;
    int width = 0;
    int height = 0;
    int sampleRate = 0;
    int channels = 0;
    int64_t bitrateBps = 0;
    std::string videoCodec;
    std::string audioCodec;
    std::string formatName;
    std::string errorMessage;
};

class ProgressTracker {
public:
    void reset();
    void update(int percent, const std::string& stage);
    void requestCancel();
    bool isCancelRequested() const;
    int getPercent() const;
    std::string getStage() const;

private:
    std::atomic<int> percent_{0};
    std::atomic<bool> cancel_{false};
    std::string stage_;
};

class DvdEngine {
public:
    bool initialize();
    std::string getEngineInfo() const;
    std::string getFfmpegVersion() const;
    std::string validateOutputPath(const std::string& targetPath) const;
    void cancelOperation();
    int getProgressPercent() const;
    std::string getLastError() const;
    void setLastError(const std::string& err);
    ProgressTracker& progress() { return progress_; }

private:
    ProgressTracker progress_;
    mutable std::string lastError_;
};

// Native converter module (libdvdconverter.so)
MediaProbeResult probeMediaFile(const std::string& filePath);
int transcodeToDvdMpeg2(
    const std::string& inputPath,
    const std::string& outputPath,
    bool isPal,
    int videoBitrateKbps,
    ProgressTracker& tracker,
    std::string& errorOut
);

// Native DVD-Video module (libdvdvideo.so)
int generateVideoTsStructure(
    const std::string& outputDir,
    const std::string& dvdAuthorXml,
    std::string& errorOut
);
std::string buildChapterListCsv(const std::vector<int64_t>& timestampsMs);

// Native DVD-Audio module (libdvdaudio.so)
int generateAudioTsStructure(
    const std::string& outputDir,
    const std::string& albumTitle,
    int groupCount,
    int trackCount,
    std::string& errorOut
);

// Native DVD Menu module (libdvdmenu.so)
int generateMenuAsset(
    const std::string& outputDir,
    const std::string& menuXml,
    std::string& errorOut
);

// Native DVD Manager & ISO module (libdvdmanager.so)
int generateIso9660Image(
    const std::string& sourceDir,
    const std::string& outputIsoPath,
    const std::string& volumeLabel,
    ProgressTracker& tracker,
    std::string& errorOut
);

std::string buildMetadataJson(const MediaProbeResult& probe);

} // namespace dvdstudio
