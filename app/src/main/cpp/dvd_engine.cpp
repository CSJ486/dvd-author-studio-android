#include "dvd_engine.h"

#ifdef HAVE_FFMPEG
extern "C" {
#include <libavutil/avutil.h>
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
}
#endif

namespace dvdstudio {

bool DvdEngine::initialize() {
    progress_.reset();
    lastError_.clear();
    return true;
}

std::string DvdEngine::getEngineInfo() const {
#ifdef HAVE_FFMPEG
    const bool hasMpeg2 = avcodec_find_encoder(AV_CODEC_ID_MPEG2VIDEO) != nullptr;
    const bool hasAc3 = avcodec_find_encoder(AV_CODEC_ID_AC3) != nullptr;
    return std::string("Native C++17 Engines Active (libdvdengine, libdvdconverter, libdvdvideo, libdvdaudio, libdvdmenu, libdvdmanager)\n")
        + "FFmpeg: " + av_version_info()
        + " | MPEG-2 Enc: " + (hasMpeg2 ? "Yes" : "No")
        + " | AC-3 Enc: " + (hasAc3 ? "Yes" : "No");
#else
    return "libdvdengine.so (C++17) built without FFmpeg headers";
#endif
}

std::string DvdEngine::getFfmpegVersion() const {
#ifdef HAVE_FFMPEG
    return std::string("FFmpeg ") + av_version_info() + " (libavcodec/libavformat/libavutil/libavfilter/libswscale/libswresample)";
#else
    return "FFmpeg headers not linked";
#endif
}

void DvdEngine::cancelOperation() {
    progress_.requestCancel();
}

int DvdEngine::getProgressPercent() const {
    return progress_.getPercent();
}

std::string DvdEngine::getLastError() const {
    return lastError_;
}

void DvdEngine::setLastError(const std::string& err) {
    lastError_ = err;
}

} // namespace dvdstudio
