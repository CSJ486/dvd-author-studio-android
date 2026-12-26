#include "dvd_engine.h"
#include <sstream>

namespace dvdstudio {

std::string buildChapterListCsv(const std::vector<int64_t>& timestampsMs) {
    if (timestampsMs.empty()) return "00:00:00.000";
    std::ostringstream oss;
    for (size_t i = 0; i < timestampsMs.size(); ++i) {
        int64_t ms = timestampsMs[i] < 0 ? 0 : timestampsMs[i];
        int64_t h = ms / 3600000;
        int64_t m = (ms % 3600000) / 60000;
        int64_t s = (ms % 60000) / 1000;
        int64_t rem = ms % 1000;
        char buf[32];
        snprintf(buf, sizeof(buf), "%02lld:%02lld:%02lld.%03lld",
                 static_cast<long long>(h),
                 static_cast<long long>(m),
                 static_cast<long long>(s),
                 static_cast<long long>(rem));
        if (i > 0) oss << ",";
        oss << buf;
    }
    return oss.str();
}

} // namespace dvdstudio
