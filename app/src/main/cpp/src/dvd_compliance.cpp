#include "dvdcore.hpp"

#include <cmath>
#include <sstream>

namespace dvdcore {

namespace {
bool isAllowedNtscRes(int w, int h) {
    return (w == 720 && h == 480) || (w == 704 && h == 480) ||
           (w == 352 && h == 480) || (w == 352 && h == 240);
}

bool isAllowedPalRes(int w, int h) {
    return (w == 720 && h == 576) || (w == 704 && h == 576) ||
           (w == 352 && h == 576) || (w == 352 && h == 288);
}

bool isSupportedAudioRate(int hz) {
    return hz == 44100 || hz == 48000 || hz == 88200 ||
           hz == 96000 || hz == 176400 || hz == 192000;
}
}  // namespace

ComplianceReport checkVideoCompliance(const VideoComplianceInput& input) {
    ComplianceReport report;

    if (input.titleCount < 1 || input.titleCount > 99) {
        report.valid = false;
        report.errors.push_back("DVD-Video supports between 1 and 99 titles.");
    }
    if (input.audioTrackCount < 1 || input.audioTrackCount > 8) {
        report.valid = false;
        report.errors.push_back("Each DVD-Video title allows 1 to 8 audio streams.");
    }
    if (input.subtitleTrackCount < 0 || input.subtitleTrackCount > 32) {
        report.valid = false;
        report.errors.push_back("Each DVD-Video title allows up to 32 subtitle streams.");
    }

    if (input.standard == TvStandard::NTSC) {
        if (!isAllowedNtscRes(input.width, input.height)) {
            report.warnings.push_back("Source resolution will be scaled to NTSC 720x480.");
        }
        if (std::abs(input.fps - 29.97) > 0.15 && std::abs(input.fps - 23.976) > 0.15) {
            report.warnings.push_back("Source frame rate will be conformed to NTSC 29.97 fps.");
        }
    } else {
        if (!isAllowedPalRes(input.width, input.height)) {
            report.warnings.push_back("Source resolution will be scaled to PAL 720x576.");
        }
        if (std::abs(input.fps - 25.0) > 0.15) {
            report.warnings.push_back("Source frame rate will be conformed to PAL 25 fps.");
        }
    }

    if (input.audioSampleRateHz != 48000) {
        report.warnings.push_back("DVD-Video audio requires 48 kHz; FFmpeg will resample automatically.");
    }

    if (input.videoKbps > 9800) {
        report.valid = false;
        report.errors.push_back("Video bitrate exceeds DVD-Video maximum of 9800 kbps.");
    }

    const int combinedKbps = input.videoKbps + input.audioKbps;
    if (combinedKbps > 10080) {
        report.valid = false;
        report.errors.push_back("Combined video + audio bitrate exceeds DVD-Video 10.08 Mbps mux limit.");
    }

    if (input.audioCodec == VideoAudioCodec::LPCM && input.audioChannels > 2 && input.videoKbps > 6000) {
        report.warnings.push_back("High-channel LPCM leaves tight headroom; consider AC-3 or lower video bitrate.");
    }

    return report;
}

int64_t calculateLpcmBitrateBps(int sampleRateHz, int bitsPerSample, int channels) {
    return static_cast<int64_t>(sampleRateHz) * static_cast<int64_t>(bitsPerSample) * static_cast<int64_t>(channels);
}

ComplianceReport checkAudioCompliance(const AudioComplianceInput& input) {
    ComplianceReport report;

    if (input.groupCount < 1 || input.groupCount > 9) {
        report.valid = false;
        report.hardBlocked = true;
        report.errors.push_back("DVD-Audio supports 1 to 9 audio groups.");
    }
    if (input.maxTracksInGroup < 1 || input.maxTracksInGroup > 99) {
        report.valid = false;
        report.hardBlocked = true;
        report.errors.push_back("Each DVD-Audio group allows 1 to 99 tracks.");
    }
    if (!isSupportedAudioRate(input.sampleRateHz)) {
        report.valid = false;
        report.hardBlocked = true;
        report.errors.push_back("DVD-Audio sample rate must be 44.1, 48, 88.2, 96, 176.4, or 192 kHz.");
    }
    if (input.bitsPerSample != 16 && input.bitsPerSample != 24) {
        report.valid = false;
        report.hardBlocked = true;
        report.errors.push_back("DVD-Audio supports 16-bit or 24-bit LPCM.");
    }
    if (input.channels < 1 || input.channels > 6) {
        report.valid = false;
        report.hardBlocked = true;
        report.errors.push_back("DVD-Audio supports 1 to 6 LPCM channels.");
    }
    if ((input.sampleRateHz == 176400 || input.sampleRateHz == 192000) && input.channels > 2) {
        report.valid = false;
        report.hardBlocked = true;
        report.errors.push_back("176.4 kHz and 192 kHz DVD-Audio tracks are limited to mono or stereo (<= 2 channels).");
    }

    const int64_t bps = calculateLpcmBitrateBps(input.sampleRateHz, input.bitsPerSample, input.channels);
    if (bps > 9600000LL) {
        report.valid = false;
        report.hardBlocked = true;
        std::ostringstream oss;
        oss << "Uncompressed LPCM stream rate (" << (static_cast<double>(bps) / 1000000.0)
            << " Mbps) exceeds the DVD-Audio 9.6 Mbps hardware ceiling. Downsample to 96 kHz / 24-bit stereo (4.61 Mbps) or 48 kHz / 24-bit 5.1 (6.91 Mbps).";
        report.errors.push_back(oss.str());
    }

    return report;
}

}  // namespace dvdcore
