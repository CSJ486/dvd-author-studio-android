#include "dvd_engine.h"
#include <sys/stat.h>
#include <fstream>

namespace dvdstudio {

int generateMenuAsset(
    const std::string& outputDir,
    const std::string& menuXml,
    std::string& errorOut
) {
    mkdir(outputDir.c_str(), 0755);
    std::ofstream ofs(outputDir + "/menu_spumux.xml", std::ios::trunc);
    if (!ofs) {
        errorOut = "Failed to write menu_spumux.xml";
        return -1;
    }
    ofs << menuXml;
    return 0;
}

} // namespace dvdstudio
