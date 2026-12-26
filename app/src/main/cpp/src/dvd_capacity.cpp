#include "dvdcore.hpp"

#include <algorithm>
#include <cmath>

namespace dvdcore {

int64_t getDiscBytes(DiscCapacity capacity, int64_t customBytes) {
    switch (capacity) {
        case DiscCapacity::DVD_5:
            return 4707319808LL;
        case DiscCapacity::DVD_9:
            return 8543666176LL;
        case DiscCapacity::CUSTOM:
            return std::max<int64_t>(customBytes, 700000000LL);
    }
    return 4707319808LL;
}

CapacityResult calculateCapacity(
    DiscCapacity capacity,
    int64_t customBytes,
    double totalVideoSeconds,
    int audioKbps,
    int subtitleKbps,
    int64_t extraAudioZoneBytes,
    int manualVideoKbps
) {
    CapacityResult res;
    res.discBytes = getDiscBytes(capacity, customBytes);

    // Reserve ~2.5% + 16 MiB for UDF/ISO descriptors, IFO/BUP tables, and VMGM menu overhead
    const int64_t pctReserve = static_cast<int64_t>(static_cast<double>(res.discBytes) * 0.025);
    const int64_t fixedReserve = 16LL * 1024LL * 1024LL;
    res.reservedOverheadBytes = pctReserve + fixedReserve;

    res.availableMediaBytes = std::max<int64_t>(0, res.discBytes - res.reservedOverheadBytes - std::max<int64_t>(0, extraAudioZoneBytes));

    if (totalVideoSeconds <= 0.1) {
        res.recommendedVideoKbps = (manualVideoKbps > 0) ? std::clamp(manualVideoKbps, 1500, 9000) : 6000;
        res.estimatedBytes = std::max<int64_t>(0, extraAudioZoneBytes);
        res.fillRatio = (res.discBytes > 0)
                            ? static_cast<double>(res.estimatedBytes) / static_cast<double>(res.discBytes)
                            : 0.0;
        res.fitsOnDisc = res.estimatedBytes <= (res.discBytes - res.reservedOverheadBytes);
        return res;
    }

    const double availableBits = static_cast<double>(res.availableMediaBytes) * 8.0;
    const double totalTotalKbps = (availableBits / totalVideoSeconds) / 1000.0;
    const int overheadAudioSubKbps = std::max(0, audioKbps) + std::max(0, subtitleKbps);
    const int maxAllowedVideoByMux = std::max(1500, 9800 - overheadAudioSubKbps);
    const int computedAuto = static_cast<int>(std::floor(totalTotalKbps)) - overheadAudioSubKbps;
    res.recommendedVideoKbps = std::clamp(computedAuto, 1500, std::min(9000, maxAllowedVideoByMux));

    const int usedVideoKbps = (manualVideoKbps > 0)
                                  ? std::clamp(manualVideoKbps, 1500, maxAllowedVideoByMux)
                                  : res.recommendedVideoKbps;

    const double videoAndAudioBytesDouble =
        (static_cast<double>(usedVideoKbps + overheadAudioSubKbps) * 1000.0 / 8.0) * totalVideoSeconds;
    // Account for ~3% MPEG-2 Program Stream pack/PES header mux overhead
    res.estimatedBytes = static_cast<int64_t>(std::llround(videoAndAudioBytesDouble * 1.03)) +
                         std::max<int64_t>(0, extraAudioZoneBytes);
    res.fillRatio = (res.discBytes > 0)
                        ? static_cast<double>(res.estimatedBytes) / static_cast<double>(res.discBytes)
                        : 0.0;
    res.fitsOnDisc = res.estimatedBytes <= (res.discBytes - res.reservedOverheadBytes);
    return res;
}

}  // namespace dvdcore
