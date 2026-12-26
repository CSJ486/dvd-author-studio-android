#include "dvd_engine.h"
#include <sys/stat.h>

namespace dvdstudio {

bool ensureProjectDirectories(const std::string& baseDir) {
    mkdir(baseDir.c_str(), 0755);
    mkdir((baseDir + "/VIDEO_TS").c_str(), 0755);
    mkdir((baseDir + "/AUDIO_TS").c_str(), 0755);
    return true;
}

} // namespace dvdstudio
