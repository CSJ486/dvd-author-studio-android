#include "dvdcore.hpp"

#include <algorithm>
#include <sstream>

namespace dvdcore {

std::string buildVideoFitFilter(TvStandard standard, AspectRatio aspect, VideoFitMode fitMode) {
    const bool isPal = (standard == TvStandard::PAL);
    const bool is169 = (aspect == AspectRatio::RATIO_16_9);
    const int targetW = 720;
    const int targetH = isPal ? 576 : 480;
    const std::string tdarFrac = is169 ? "16/9" : "4/3";
    const std::string tsarFrac = isPal
        ? (is169 ? "64/45" : "16/15")
        : (is169 ? "32/27" : "8/9");

    std::ostringstream vf;
    switch (fitMode) {
        case VideoFitMode::COVER:
            vf << "scale=w='if(gt(dar,(" << tdarFrac << ")),max(" << targetW
               << ",ceil(" << targetH << "*dar/(" << tsarFrac << ")/2)*2)," << targetW << ")':"
               << "h='if(gt(dar,(" << tdarFrac << "))," << targetH
               << ",max(" << targetH << ",ceil(" << targetW << "*(" << tsarFrac << ")/dar/2)*2))',"
               << "crop=" << targetW << ":" << targetH << ":(iw-" << targetW << ")/2:(ih-" << targetH << ")/2,"
               << "setsar=" << tsarFrac << ",setdar=" << tdarFrac;
            break;
        case VideoFitMode::STRETCH:
            vf << "scale=" << targetW << ":" << targetH
               << ",setsar=" << tsarFrac << ",setdar=" << tdarFrac;
            break;
        case VideoFitMode::PAD:
        default:
            vf << "scale=w='if(gt(dar,(" << tdarFrac << "))," << targetW
               << ",max(2,min(" << targetW << ",trunc(" << targetH << "*dar/(" << tsarFrac << ")/2)*2)))':"
               << "h='if(gt(dar,(" << tdarFrac << ")),max(2,min(" << targetH
               << ",trunc(" << targetW << "*(" << tsarFrac << ")/dar/2)*2))," << targetH << ")',"
               << "pad=" << targetW << ":" << targetH << ":(ow-iw)/2:(oh-ih)/2:color=black,"
               << "setsar=" << tsarFrac << ",setdar=" << tdarFrac;
            break;
    }
    return vf.str();
}

std::vector<std::string> buildVideoTranscodeArgs(const TranscodePresetInput& input) {
    if (input.remuxCopy && input.audioStreams.size() <= 1 && input.fitMode == VideoFitMode::PAD) {
        return {
            "-y",
            "-i", input.inputPath,
            "-c", "copy",
            "-f", "dvd",
            input.outputPath
        };
    }

    const bool isPal = (input.standard == TvStandard::PAL);
    const int vKbps = std::clamp(input.videoKbps, 1500, 9000);
    const bool useMultiAudio = !input.audioStreams.empty();

    std::vector<std::string> args;
    args.push_back("-y");
    args.push_back("-i");
    args.push_back(input.inputPath);
    if (useMultiAudio) {
        args.push_back("-map");
        args.push_back("0:v:0");
        for (const auto& s : input.audioStreams) {
            const int srcIdx = std::max(0, s.sourceStreamIndex);
            args.push_back("-map");
            args.push_back("0:a:" + std::to_string(srcIdx));
        }
    }
    args.push_back("-target");
    args.push_back(isPal ? "pal-dvd" : "ntsc-dvd");
    args.push_back("-c:v");
    args.push_back("mpeg2video");
    args.push_back("-b:v");
    args.push_back(std::to_string(vKbps) + "k");
    args.push_back("-maxrate");
    args.push_back("9000k");
    args.push_back("-bufsize");
    args.push_back("1835k");
    args.push_back("-aspect");
    args.push_back(input.aspect == AspectRatio::RATIO_16_9 ? "16:9" : "4:3");
    args.push_back("-pix_fmt");
    args.push_back("yuv420p");

    std::ostringstream vf;
    if (input.deinterlace) {
        if (input.scanMode == ScanMode::PROGRESSIVE) {
            vf << "bwdif=mode=send_frame,";
        } else {
            // Double field rate before scaling so re-interlacing uses clean progressive 50/59.94 fps frames
            vf << "bwdif=mode=send_field,";
        }
    }
    vf << buildVideoFitFilter(input.standard, input.aspect, input.fitMode);

    const bool useInterlace = (input.scanMode == ScanMode::INTERLACED_TFF || input.scanMode == ScanMode::INTERLACED_BFF);
    if (useInterlace) {
        const double effectiveFps = (input.sourceFps > 0.0)
            ? (input.deinterlace ? input.sourceFps * 2.0 : input.sourceFps)
            : (input.deinterlace ? 59.94 : 29.97);
        const bool isDoubleRate = (effectiveFps >= 45.0);
        const bool isTff = (input.scanMode == ScanMode::INTERLACED_TFF);
        if (isDoubleRate) {
            vf << (isTff ? ",tinterlace=mode=interleave_top" : ",tinterlace=mode=interleave_bottom");
        } else {
            // Low framerate (e.g. 25, 29.97 fps): generate a new frame per field pair without dropping frames
            vf << ",tinterlace=6," << (isTff ? "setfield=tff" : "setfield=bff");
        }
        args.push_back("-flags");
        args.push_back("+ilme+ildct");
        args.push_back("-top");
        args.push_back(isTff ? "1" : "0");
    }

    if (isPal && input.palSpeedup4Pct) {
        // Speed up 23.976 fps film PTS cleanly to 25 fps with matching audio tempo
        vf << ",setpts=PTS/1.0427083";
    }
    args.push_back("-vf");
    args.push_back(vf.str());

    if (isPal && input.palSpeedup4Pct) {
        args.push_back("-r");
        args.push_back("25");
    } else if (!isPal && input.pulldown23976 && !useInterlace) {
        args.push_back("-r");
        args.push_back("24000/1001");
    }

    if (useMultiAudio) {
        bool anyDca = false;
        for (const auto& s : input.audioStreams) {
            if (s.codec == VideoAudioCodec::DCA) anyDca = true;
        }
        if (anyDca) {
            args.push_back("-strict");
            args.push_back("-2");
        }
        for (size_t i = 0; i < input.audioStreams.size(); ++i) {
            const auto& s = input.audioStreams[i];
            const std::string idx = std::to_string(i);
            const int ch = std::clamp(s.channels, 1, 6);
            const int sr = 48000;
            const bool useSurroundUpmix =
                (s.codec == VideoAudioCodec::AC3 || s.codec == VideoAudioCodec::DCA) &&
                ch == 6 &&
                s.sourceChannels > 0 &&
                s.sourceChannels <= 2;

            std::vector<std::string> afParts;
            if (isPal && input.palSpeedup4Pct) {
                afParts.push_back("atempo=1.0427083");
            }
            if (s.delayMs > 0) {
                afParts.push_back("adelay=" + std::to_string(s.delayMs) + ":all=1");
            } else if (s.delayMs < 0) {
                std::ostringstream trim;
                trim.precision(3);
                trim << std::fixed << (-s.delayMs / 1000.0);
                afParts.push_back("atrim=start=" + trim.str() + ",asetpts=PTS-STARTPTS");
            }
            if (useSurroundUpmix) {
                afParts.push_back("surround=chl_out=5.1");
            }
            if ((isPal && input.palSpeedup4Pct) || s.delayMs != 0) {
                afParts.push_back("aresample=48000");
            }
            if (!afParts.empty()) {
                std::ostringstream af;
                for (size_t p = 0; p < afParts.size(); ++p) {
                    if (p > 0) af << ",";
                    af << afParts[p];
                }
                args.push_back("-filter:a:" + idx);
                args.push_back(af.str());
            }

            switch (s.codec) {
                case VideoAudioCodec::AC3: {
                    const int aKbps = std::clamp(s.bitrateKbps, 128, 448);
                    args.push_back("-c:a:" + idx);
                    args.push_back("ac3");
                    args.push_back("-b:a:" + idx);
                    args.push_back(std::to_string(aKbps) + "k");
                    args.push_back("-ar:a:" + idx);
                    args.push_back(std::to_string(sr));
                    args.push_back("-ac:a:" + idx);
                    args.push_back(std::to_string(ch));
                    break;
                }
                case VideoAudioCodec::MP2: {
                    const int aKbps = std::clamp(s.bitrateKbps, 128, 384);
                    args.push_back("-c:a:" + idx);
                    args.push_back("mp2");
                    args.push_back("-b:a:" + idx);
                    args.push_back(std::to_string(aKbps) + "k");
                    args.push_back("-ar:a:" + idx);
                    args.push_back(std::to_string(sr));
                    args.push_back("-ac:a:" + idx);
                    args.push_back(std::to_string(std::min(ch, 2)));
                    break;
                }
                case VideoAudioCodec::LPCM:
                    args.push_back("-c:a:" + idx);
                    args.push_back("pcm_dvd");
                    args.push_back("-sample_fmt:a:" + idx);
                    args.push_back("s16");
                    args.push_back("-ar:a:" + idx);
                    args.push_back(std::to_string(sr));
                    args.push_back("-ac:a:" + idx);
                    args.push_back(std::to_string(std::min(ch, 2)));
                    break;
                case VideoAudioCodec::DCA: {
                    const int aKbps = std::clamp(s.bitrateKbps, 384, 1536);
                    args.push_back("-c:a:" + idx);
                    args.push_back("dca");
                    args.push_back("-b:a:" + idx);
                    args.push_back(std::to_string(aKbps) + "k");
                    args.push_back("-ar:a:" + idx);
                    args.push_back(std::to_string(sr));
                    args.push_back("-ac:a:" + idx);
                    args.push_back(std::to_string(ch));
                    break;
                }
            }
        }
    } else {
        const int ch = std::clamp(input.audioChannels, 1, 6);
        const bool useSurroundUpmix =
            (input.audioCodec == VideoAudioCodec::AC3 || input.audioCodec == VideoAudioCodec::DCA) &&
            ch == 6 &&
            input.sourceAudioChannels > 0 &&
            input.sourceAudioChannels <= 2;

        std::vector<std::string> afParts;
        if (isPal && input.palSpeedup4Pct) {
            afParts.push_back("atempo=1.0427083");
        }
        if (useSurroundUpmix) {
            afParts.push_back("surround=chl_out=5.1");
        }
        if (isPal && input.palSpeedup4Pct) {
            afParts.push_back("aresample=48000");
        }
        if (!afParts.empty()) {
            std::ostringstream af;
            for (size_t i = 0; i < afParts.size(); ++i) {
                if (i > 0) af << ",";
                af << afParts[i];
            }
            args.push_back("-af");
            args.push_back(af.str());
        }

        switch (input.audioCodec) {
            case VideoAudioCodec::AC3: {
                const int aKbps = std::clamp(input.audioKbps, 128, 448);
                args.push_back("-c:a");
                args.push_back("ac3");
                args.push_back("-b:a");
                args.push_back(std::to_string(aKbps) + "k");
                args.push_back("-ar");
                args.push_back("48000");
                args.push_back("-ac");
                args.push_back(std::to_string(ch));
                break;
            }
            case VideoAudioCodec::MP2: {
                const int aKbps = std::clamp(input.audioKbps, 128, 384);
                args.push_back("-c:a");
                args.push_back("mp2");
                args.push_back("-b:a");
                args.push_back(std::to_string(aKbps) + "k");
                args.push_back("-ar");
                args.push_back("48000");
                args.push_back("-ac");
                args.push_back(std::to_string(std::min(ch, 2)));
                break;
            }
            case VideoAudioCodec::LPCM:
                args.push_back("-c:a");
                args.push_back("pcm_dvd");
                args.push_back("-sample_fmt");
                args.push_back("s16");
                args.push_back("-ar");
                args.push_back("48000");
                args.push_back("-ac");
                args.push_back(std::to_string(std::min(ch, 2)));
                break;
            case VideoAudioCodec::DCA: {
                const int aKbps = std::clamp(input.audioKbps, 384, 1536);
                args.push_back("-c:a");
                args.push_back("dca");
                args.push_back("-strict");
                args.push_back("-2");
                args.push_back("-b:a");
                args.push_back(std::to_string(aKbps) + "k");
                args.push_back("-ar");
                args.push_back("48000");
                args.push_back("-ac");
                args.push_back(std::to_string(ch));
                break;
            }
        }
    }

    if (!input.chaptersCommaSeparated.empty()) {
        args.push_back("-force_key_frames");
        args.push_back(input.chaptersCommaSeparated);
    }

    args.push_back("-f");
    args.push_back("dvd");
    args.push_back(input.outputPath);
    return args;
}

std::vector<std::string> buildDvdaWavConvertArgs(
    const std::string& inputPath,
    const std::string& outputWavPath,
    int targetSampleRateHz,
    int targetBitsPerSample,
    int channels
) {
    const int sr = (targetSampleRateHz > 0) ? targetSampleRateHz : 96000;
    const int bits = (targetBitsPerSample == 16) ? 16 : 24;
    const int ch = std::clamp(channels, 1, 6);
    return {
        "-y",
        "-i", inputPath,
        "-vn",
        "-map_metadata", "-1",
        "-flags", "+bitexact",
        "-c:a", (bits == 16 ? "pcm_s16le" : "pcm_s24le"),
        "-ar", std::to_string(sr),
        "-ac", std::to_string(ch),
        "-f", "wav",
        outputWavPath
    };
}

namespace {
std::string mlpChannelLayoutForCount(int channels) {
    switch (channels) {
        case 1: return "mono";
        case 2: return "stereo";
        case 3: return "3.0";
        case 4: return "quad";
        case 5: return "5.0";
        case 6: return "5.1";
        default: return "stereo";
    }
}
}  // namespace

std::vector<std::string> buildDvdaMlpEncodeArgs(
    const std::string& inputPath,
    const std::string& outputMlpPath,
    int targetSampleRateHz,
    int targetBitsPerSample,
    int channels,
    int restartIntervalFrames,
    bool lossyPreprocessFallback,
    int sourceChannels
) {
    const int sr = (targetSampleRateHz > 0) ? targetSampleRateHz : 96000;
    const int bits = (targetBitsPerSample == 16 || targetBitsPerSample == 20) ? targetBitsPerSample : 24;
    const int ch = std::clamp(channels, 1, 6);
    // At 48/96/192 kHz one AU is 40/80/160 samples = 0.833 ms; 6 AUs = 5.0 ms restart blocks.
    const int interval = std::clamp(restartIntervalFrames, 6, 128);
    const std::string layout = mlpChannelLayoutForCount(ch);
    const std::string sfmt = (bits == 16) ? "s16p" : "s32p";
    const bool useSurroundUpmix = (ch == 6 && sourceChannels > 0 && sourceChannels <= 2);

    std::ostringstream af;
    if (useSurroundUpmix) {
        af << "surround=chl_out=5.1,";
    }
    if (lossyPreprocessFallback) {
        // Gentle high-band rolloff & dynamic conditioning reduces lossless entropy to fit 9.6 Mbps ceiling
        const int lpHz = (sr >= 88200) ? 28000 : 18500;
        af << "highpass=f=18,lowpass=f=" << lpHz << ",";
    }
    af << "aresample=" << sr << ",aformat=sample_fmts=" << sfmt << ":channel_layouts=" << layout;

    std::vector<std::string> args = {
        "-y",
        "-i", inputPath,
        "-vn",
        "-map_metadata", "-1",
        "-af", af.str(),
        "-c:a", "mlp",
        "-strict", "-2",
        "-sample_fmt", sfmt,
        "-ar", std::to_string(sr),
        "-max_interval", std::to_string(interval)
    };
    if (bits != 16) {
        args.push_back("-bits_per_raw_sample");
        args.push_back(std::to_string(bits));
    }
    args.push_back("-f");
    args.push_back("mlp");
    args.push_back(outputMlpPath);
    return args;
}

std::vector<std::string> buildStandaloneConvertArgs(
    const std::string& presetId,
    const std::string& inputPath,
    const std::string& outputPath,
    TvStandard standard
) {
    const bool isPal = (standard == TvStandard::PAL);
    const std::string target = isPal ? "pal-dvd" : "ntsc-dvd";
    const std::string sizeFilter = isPal
        ? "scale=720:576:force_original_aspect_ratio=decrease,pad=720:576:(ow-iw)/2:(oh-ih)/2,setsar=1"
        : "scale=720:480:force_original_aspect_ratio=decrease,pad=720:480:(ow-iw)/2:(oh-ih)/2,setsar=1";

    if (presetId == "dvd_mpeg2") {
        return {
            "-y", "-i", inputPath,
            "-target", target,
            "-c:v", "mpeg2video", "-b:v", "6000k", "-maxrate", "9000k", "-bufsize", "1835k",
            "-vf", sizeFilter, "-pix_fmt", "yuv420p",
            "-c:a", "ac3", "-b:a", "224k", "-ar", "48000",
            "-f", "dvd", outputPath
        };
    }
    if (presetId == "mpeg2_elementary") {
        return {
            "-y", "-i", inputPath,
            "-c:v", "mpeg2video", "-b:v", "6000k", "-maxrate", "9000k", "-bufsize", "1835k",
            "-vf", sizeFilter, "-pix_fmt", "yuv420p", "-an",
            "-f", "mpeg2video", outputPath
        };
    }
    if (presetId == "ac3_48k") {
        return {
            "-y", "-i", inputPath, "-vn",
            "-c:a", "ac3", "-b:a", "384k", "-ar", "48000",
            "-f", "ac3", outputPath
        };
    }
    if (presetId == "lpcm_16_48") {
        return {
            "-y", "-i", inputPath, "-vn",
            "-c:a", "pcm_s16le", "-ar", "48000", "-ac", "2",
            "-f", "wav", outputPath
        };
    }
    if (presetId == "lpcm_24_96") {
        return {
            "-y", "-i", inputPath, "-vn",
            "-c:a", "pcm_s24le", "-ar", "96000", "-ac", "2",
            "-f", "wav", outputPath
        };
    }
    // flac_lossless
    return {
        "-y", "-i", inputPath, "-vn",
        "-c:a", "flac",
        "-f", "flac", outputPath
    };
}

std::vector<std::string> buildSlideshowConcatArgs(
    const std::string& concatListPath,
    const std::string& audioPath,
    const std::string& outputMpgPath,
    TvStandard standard,
    AspectRatio aspect,
    int videoKbps,
    double totalDurationSeconds
) {
    const bool isPal = (standard == TvStandard::PAL);
    const int w = 720;
    const int h = isPal ? 576 : 480;
    const int vKbps = std::clamp(videoKbps, 2000, 8500);

    std::ostringstream vf;
    vf << "scale=" << w << ":" << h
       << ":force_original_aspect_ratio=decrease,pad=" << w << ":" << h
       << ":(ow-iw)/2:(oh-ih)/2,setsar=1,format=yuv420p";

    std::vector<std::string> args = {
        "-y",
        "-f", "concat",
        "-safe", "0",
        "-i", concatListPath
    };

    if (!audioPath.empty()) {
        args.push_back("-stream_loop");
        args.push_back("-1");
        args.push_back("-i");
        args.push_back(audioPath);
        args.push_back("-shortest");
    } else {
        args.push_back("-f");
        args.push_back("lavfi");
        args.push_back("-i");
        args.push_back("anullsrc=channel_layout=stereo:sample_rate=48000");
        if (totalDurationSeconds > 0.0) {
            args.push_back("-t");
            args.push_back(std::to_string(totalDurationSeconds));
        }
    }

    args.insert(args.end(), {
        "-target", (isPal ? "pal-dvd" : "ntsc-dvd"),
        "-c:v", "mpeg2video",
        "-b:v", std::to_string(vKbps) + "k",
        "-maxrate", "9000k",
        "-bufsize", "1835k",
        "-aspect", (aspect == AspectRatio::RATIO_16_9 ? "16:9" : "4:3"),
        "-vf", vf.str(),
        "-c:a", "ac3",
        "-b:a", "224k",
        "-ar", "48000",
        "-ac", "2",
        "-f", "dvd",
        outputMpgPath
    });
    return args;
}

}  // namespace dvdcore
