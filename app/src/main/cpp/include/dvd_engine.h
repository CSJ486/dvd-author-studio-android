#pragma once

#include <atomic>
#include <string>

namespace dvdstudio {

class DvdEngine {
public:
    bool initialize();
    std::string getEngineInfo() const;
    std::string getFfmpegVersion() const;
    std::string validateOutputPath(const std::string& targetPath) const;
    void cancelOperation();
    int getProgressPercent() const;
    std::string getLastError() const;

private:
    std::atomic<bool> cancelRequested_{false};
    std::atomic<int> progressPercent_{0};
    mutable std::string lastError_;
};

} // namespace dvdstudio
