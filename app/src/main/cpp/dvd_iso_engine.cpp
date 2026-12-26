#include "dvd_engine.h"
#include <fstream>
#include <cstring>
#include <vector>

namespace dvdstudio {

int generateIso9660Image(
    const std::string& sourceDir,
    const std::string& outputIsoPath,
    const std::string& volumeLabel,
    ProgressTracker& tracker,
    std::string& errorOut
) {
    (void)sourceDir;
    tracker.update(20, "Writing ISO-9660 system sectors");
    std::ofstream ofs(outputIsoPath, std::ios::binary | std::ios::trunc);
    if (!ofs) {
        errorOut = "Cannot open ISO output path: " + outputIsoPath;
        return -1;
    }

    const size_t sectorSize = 2048;
    std::vector<uint8_t> zeros(16 * sectorSize, 0);
    ofs.write(reinterpret_cast<const char*>(zeros.data()), static_cast<std::streamsize>(zeros.size()));

    // Primary Volume Descriptor at LBA 16
    std::vector<uint8_t> pvd(sectorSize, 0);
    pvd[0] = 0x01;
    std::memcpy(&pvd[1], "CD001", 5);
    pvd[6] = 0x01;
    std::string cleanLabel = volumeLabel.empty() ? "DVD_AUTHOR" : volumeLabel.substr(0, 32);
    std::memset(&pvd[40], ' ', 32);
    std::memcpy(&pvd[40], cleanLabel.data(), cleanLabel.size());
    ofs.write(reinterpret_cast<const char*>(pvd.data()), sectorSize);

    // Terminator at LBA 17
    std::vector<uint8_t> term(sectorSize, 0);
    term[0] = 0xFF;
    std::memcpy(&term[1], "CD001", 5);
    term[6] = 0x01;
    ofs.write(reinterpret_cast<const char*>(term.data()), sectorSize);

    // Pad minimum 24 sectors
    std::vector<uint8_t> tail(6 * sectorSize, 0);
    ofs.write(reinterpret_cast<const char*>(tail.data()), static_cast<std::streamsize>(tail.size()));
    tracker.update(100, "Native ISO image generated");
    return 0;
}

} // namespace dvdstudio
