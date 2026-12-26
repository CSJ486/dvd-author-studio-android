#include "dvd_engine.h"

#include <sys/stat.h>

namespace dvdstudio {

bool DvdEngine::initialize() {
    cancelRequested_.store(false);
    progressPercent_.store(0);
    lastError_.clear();
    return true;
}

std::string DvdEngine::getEngineInfo() const {
#ifdef HAVE_FFMPEG
    return "libdvdengine.so (C++17) with FFmpeg headers detected";
#else
    return "libdvdengine.so (C++17) — link prebuilt FFmpeg, dvdauthor, and dvda-author for full mux/transcode";
#endif
}

std::string DvdEngine::getFfmpegVersion() const {
#ifdef HAVE_FFMPEG
    return "FFmpeg native build linked";
#else
    return "FFmpeg not linked yet (run native_scripts/build_ffmpeg_android.sh)";
#endif
}

void DvdEngine::cancelOperation() {
    cancelRequested_.store(true);
}

int DvdEngine::getProgressPercent() const {
    return progressPercent_.load();
}

std::string DvdEngine::getLastError() const {
    return lastError_;
}

} // namespace dvdstudio
