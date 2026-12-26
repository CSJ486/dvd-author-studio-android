#include "dvd_engine.h"

#include <sys/stat.h>
#include <fstream>
#include <cstring>

namespace dvdstudio {

std::string DvdEngine::validateOutputPath(const std::string& targetPath) const {
    struct stat st {};
    if (stat(targetPath.c_str(), &st) != 0) {
        lastError_ = "Path does not exist: " + targetPath;
        return "ERROR: " + lastError_;
    }

    if (S_ISREG(st.st_mode)) {
        std::ifstream ifs(targetPath, std::ios::binary);
        if (!ifs) {
            lastError_ = "Cannot open file for validation";
            return "ERROR: " + lastError_;
        }
        // Check ISO-9660 Primary Volume Descriptor at sector 16 (offset 32768)
        ifs.seekg(16 * 2048);
        char magic[6] = {0};
        ifs.read(magic, 6);
        if (ifs.gcount() == 6 && magic[0] == 1 && std::memcmp(magic + 1, "CD001", 5) == 0) {
            return "OK: Valid ISO-9660 CD001 Primary Volume Descriptor detected";
        }
        return "WARN: File exists (" + std::to_string(st.st_size) + " bytes) but no CD001 signature at LBA 16";
    }

    if (S_ISDIR(st.st_mode)) {
        struct stat sub {};
        bool hasVideo = stat((targetPath + "/VIDEO_TS").c_str(), &sub) == 0 && S_ISDIR(sub.st_mode);
        bool hasAudio = stat((targetPath + "/AUDIO_TS").c_str(), &sub) == 0 && S_ISDIR(sub.st_mode);
        if (!hasVideo && !hasAudio) {
            return "WARN: Directory exists, neither VIDEO_TS nor AUDIO_TS found";
        }
        return std::string("OK: Directory contains ") +
               (hasVideo ? "VIDEO_TS " : "") +
               (hasAudio ? "AUDIO_TS" : "");
    }

    return "WARN: Unsupported filesystem entry type";
}

} // namespace dvdstudio
