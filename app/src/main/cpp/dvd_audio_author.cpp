#include "dvd_engine.h"
#include <sys/stat.h>
#include <fstream>
#include <cstring>
#include <vector>

namespace dvdstudio {

static void writeAudioIfoHeader(const std::string& path, const char* magic12, uint8_t groups) {
    std::vector<uint8_t> sector(2048, 0);
    std::memcpy(sector.data(), magic12, 12);
    sector[0x20] = 0x00;
    sector[0x21] = 0x12; // DVD-Audio spec v1.2
    sector[0x3E] = 0x00;
    sector[0x3F] = groups;
    std::ofstream ofs(path, std::ios::binary | std::ios::trunc);
    if (ofs) {
        ofs.write(reinterpret_cast<const char*>(sector.data()), static_cast<std::streamsize>(sector.size()));
    }
}

int generateAudioTsStructure(
    const std::string& outputDir,
    const std::string& albumTitle,
    int groupCount,
    int trackCount,
    std::string& errorOut
) {
    const std::string audioTs = outputDir + "/AUDIO_TS";
    mkdir(outputDir.c_str(), 0755);
    mkdir(audioTs.c_str(), 0755);

    if (groupCount < 1 || groupCount > 9) groupCount = 1;
    writeAudioIfoHeader(audioTs + "/AUDIO_TS.IFO", "DVDAUDIO-AMG", static_cast<uint8_t>(groupCount));
    writeAudioIfoHeader(audioTs + "/AUDIO_TS.BUP", "DVDAUDIO-AMG", static_cast<uint8_t>(groupCount));
    writeAudioIfoHeader(audioTs + "/ATS_01_0.IFO", "DVDAUDIO-ATS", static_cast<uint8_t>(trackCount));
    writeAudioIfoHeader(audioTs + "/ATS_01_0.BUP", "DVDAUDIO-ATS", static_cast<uint8_t>(trackCount));

    std::ofstream metaOut(outputDir + "/dvda_album.txt", std::ios::trunc);
    if (!metaOut) {
        errorOut = "Unable to write dvda_album.txt";
        return -1;
    }
    metaOut << "ALBUM=" << albumTitle << "\nGROUPS=" << groupCount << "\nTRACKS=" << trackCount << "\n";
    return 0;
}

} // namespace dvdstudio
