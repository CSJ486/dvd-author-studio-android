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

    const int effectiveAudioKbps = (input.audioCodec == VideoAudioCodec::LPCM)
        ? (input.audioChannels <= 1 ? 768 : 1536)
        : input.audioKbps;
    const int combinedKbps = input.videoKbps + effectiveAudioKbps;
    if (combinedKbps > 10080) {
        report.valid = false;
        report.errors.push_back("Combined video + audio bitrate exceeds DVD-Video 10.08 Mbps mux limit.");
    }

    if (input.audioCodec == VideoAudioCodec::LPCM && input.audioChannels > 2) {
        report.warnings.push_back("DVD-Video 16-bit LPCM uses stereo/mono (1536/768 kbps); 5.1 requires AC-3 or DCA/DTS.");
    }
    if (input.audioCodec == VideoAudioCodec::DCA) {
        report.warnings.push_back("DCA/DTS uses FFmpeg's experimental encoder (-strict -2); 768 or 1536 kbps recommended and some players expect AC-3 as primary audio.");
    }

    return report;
}

int64_t calculateLpcmBitrateBps(int sampleRateHz, int bitsPerSample, int channels) {
    return static_cast<int64_t>(sampleRateHz) * static_cast<int64_t>(bitsPerSample) * static_cast<int64_t>(channels);
}

ComplianceReport checkAudioCompliance(const AudioComplianceInput& input) {
    ComplianceReport report;
    const bool isMlp = (input.audioCodec == DvdaAudioCodec::MLP);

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
    if (isMlp) {
        if (input.bitsPerSample != 16 && input.bitsPerSample != 20 && input.bitsPerSample != 24) {
            report.valid = false;
            report.hardBlocked = true;
            report.errors.push_back("MLP supports 16-, 20-, or 24-bit audio.");
        }
    } else {
        if (input.bitsPerSample != 16 && input.bitsPerSample != 24) {
            report.valid = false;
            report.hardBlocked = true;
            report.errors.push_back("Uncompressed LPCM supports 16-bit or 24-bit (select MLP for 20-bit).");
        }
    }
    if (input.channels < 1 || input.channels > 6) {
        report.valid = false;
        report.hardBlocked = true;
        report.errors.push_back("DVD-Audio supports 1 to 6 channels (mono up to 5.1 surround).");
    }
    if ((input.sampleRateHz == 176400 || input.sampleRateHz == 192000) && input.channels > 2) {
        report.valid = false;
        report.hardBlocked = true;
        report.errors.push_back("176.4 kHz and 192 kHz DVD-Audio tracks are limited to mono or stereo (<= 2 channels).");
    }

    const int64_t rawBps = calculateLpcmBitrateBps(input.sampleRateHz, input.bitsPerSample, input.channels);
    if (!isMlp) {
        if (rawBps > 9600000LL) {
            report.valid = false;
            report.hardBlocked = true;
            std::ostringstream oss;
            oss << "Uncompressed LPCM stream rate (" << (static_cast<double>(rawBps) / 1000000.0)
                << " Mbps) exceeds the DVD-Audio 9.6 Mbps hardware ceiling. Switch to MLP lossless packing or lower rate/channels.";
            report.errors.push_back(oss.str());
        }
    } else {
        // Lossless MLP compresses PCM ~45-65%; verify estimated compressed peak stays within 9.6 Mbps
        const int64_t estMlpBps = (rawBps * 62LL) / 100LL;
        if (estMlpBps > 9600000LL) {
            report.warnings.push_back(
                "Estimated MLP stream rate approaches 9.6 Mbps ceiling; lossy quantization fallback will engage automatically if needed."
            );
        } else if (rawBps > 9600000LL) {
            report.warnings.push_back(
                "Uncompressed PCM exceeds 9.6 Mbps; MLP packs this stream within the 9.6 Mbps DVD-Audio ceiling."
            );
        }
    }

    return report;
}

}  // namespace dvdcore
