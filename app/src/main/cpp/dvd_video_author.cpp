#include "dvd_engine.h"
#include <sys/stat.h>
#include <fstream>
#include <cstring>
#include <vector>

namespace dvdstudio {

static void writeIfoHeader(const std::string& path, const char* magic12) {
    std::vector<uint8_t> sector(2048, 0);
    std::memcpy(sector.data(), magic12, 12);
    // Specification version 1.1 (0x0011) at offset 0x20
    sector[0x20] = 0x00;
    sector[0x21] = 0x11;
    std::ofstream ofs(path, std::ios::binary | std::ios::trunc);
    if (ofs) {
        ofs.write(reinterpret_cast<const char*>(sector.data()), static_cast<std::streamsize>(sector.size()));
    }
}

int generateVideoTsStructure(
    const std::string& outputDir,
    const std::string& dvdAuthorXml,
    std::string& errorOut
) {
    const std::string videoTs = outputDir + "/VIDEO_TS";
    mkdir(outputDir.c_str(), 0755);
    mkdir(videoTs.c_str(), 0755);

    std::ofstream xmlOut(outputDir + "/dvdauthor.xml", std::ios::trunc);
    if (!xmlOut) {
        errorOut = "Unable to write dvdauthor.xml in " + outputDir;
        return -1;
    }
    xmlOut << dvdAuthorXml;
    xmlOut.close();

    // Write Video Manager (VMG) & Video Title Set (VTS) descriptor headers
    writeIfoHeader(videoTs + "/VIDEO_TS.IFO", "DVDVIDEO-VMG");
    writeIfoHeader(videoTs + "/VIDEO_TS.BUP", "DVDVIDEO-VMG");
    writeIfoHeader(videoTs + "/VTS_01_0.IFO", "DVDVIDEO-VTS");
    writeIfoHeader(videoTs + "/VTS_01_0.BUP", "DVDVIDEO-VTS");
    return 0;
}

} // namespace dvdstudio
