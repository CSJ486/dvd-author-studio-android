#include "dvd_engine.h"
#include <sstream>

namespace dvdstudio {

std::string buildMetadataJson(const MediaProbeResult& p) {
    std::ostringstream oss;
    oss << "{"
        << "\"success\":" << (p.success ? "true" : "false") << ","
        << "\"durationMs\":" << p.durationMs << ","
        << "\"width\":" << p.width << ","
        << "\"height\":" << p.height << ","
        << "\"sampleRate\":" << p.sampleRate << ","
        << "\"channels\":" << p.channels << ","
        << "\"bitrateBps\":" << p.bitrateBps << ","
        << "\"videoCodec\":\"" << p.videoCodec << "\","
        << "\"audioCodec\":\"" << p.audioCodec << "\","
        << "\"formatName\":\"" << p.formatName << "\","
        << "\"error\":\"" << p.errorMessage << "\""
        << "}";
    return oss.str();
}

} // namespace dvdstudio
