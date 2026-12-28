#include "dvdcore.hpp"

#include <jni.h>
#include <sstream>
#include <string>
#include <vector>

namespace {

std::string jstrToStd(JNIEnv* env, jstring js) {
    if (!js) return "";
    const char* raw = env->GetStringUTFChars(js, nullptr);
    if (!raw) return "";
    std::string out(raw);
    env->ReleaseStringUTFChars(js, raw);
    return out;
}

jobjectArray vecToJStringArray(JNIEnv* env, const std::vector<std::string>& vec) {
    jclass strCls = env->FindClass("java/lang/String");
    jobjectArray arr = env->NewObjectArray(static_cast<jsize>(vec.size()), strCls, nullptr);
    for (size_t i = 0; i < vec.size(); ++i) {
        jstring s = env->NewStringUTF(vec[i].c_str());
        env->SetObjectArrayElement(arr, static_cast<jsize>(i), s);
        env->DeleteLocalRef(s);
    }
    return arr;
}

std::vector<std::string> splitPipe(const std::string& s) {
    std::vector<std::string> out;
    if (s.empty()) return out;
    std::stringstream ss(s);
    std::string item;
    while (std::getline(ss, item, '|')) {
        out.push_back(item);
    }
    return out;
}

std::vector<std::string> splitPipeKeepEmpty(const std::string& s) {
    std::vector<std::string> out;
    if (s.empty()) return out;
    size_t start = 0;
    while (true) {
        const size_t pos = s.find('|', start);
        if (pos == std::string::npos) {
            out.push_back(s.substr(start));
            break;
        }
        out.push_back(s.substr(start, pos - start));
        start = pos + 1;
    }
    return out;
}

dvdcore::TvStandard toTvStd(jint code) {
    return (code == 1) ? dvdcore::TvStandard::PAL : dvdcore::TvStandard::NTSC;
}

dvdcore::AspectRatio toAspect(jint code) {
    return (code == 1) ? dvdcore::AspectRatio::RATIO_4_3 : dvdcore::AspectRatio::RATIO_16_9;
}

dvdcore::DiscCapacity toDiscCap(jint code) {
    if (code == 1) return dvdcore::DiscCapacity::DVD_9;
    if (code == 2) return dvdcore::DiscCapacity::CUSTOM;
    return dvdcore::DiscCapacity::DVD_5;
}

dvdcore::VideoAudioCodec toAudioCodec(jint code) {
    if (code == 1) return dvdcore::VideoAudioCodec::MP2;
    if (code == 2) return dvdcore::VideoAudioCodec::LPCM;
    if (code == 3) return dvdcore::VideoAudioCodec::DCA;
    return dvdcore::VideoAudioCodec::AC3;
}

dvdcore::ScanMode toScanMode(jint code) {
    if (code == 1) return dvdcore::ScanMode::INTERLACED_TFF;
    if (code == 2) return dvdcore::ScanMode::INTERLACED_BFF;
    if (code == 3) return dvdcore::ScanMode::INTERLACEX2;
    return dvdcore::ScanMode::PROGRESSIVE;
}

dvdcore::VideoFitMode toFitMode(jint code) {
    if (code == 1) return dvdcore::VideoFitMode::COVER;
    if (code == 2) return dvdcore::VideoFitMode::STRETCH;
    return dvdcore::VideoFitMode::PAD;
}

dvdcore::ResolutionProfile toResolutionProfile(jint code) {
    if (code == 1) return dvdcore::ResolutionProfile::D1_704;
    if (code == 2) return dvdcore::ResolutionProfile::HALF_D1;
    if (code == 3) return dvdcore::ResolutionProfile::SIF;
    return dvdcore::ResolutionProfile::FULL_D1;
}

dvdcore::RateControlMode toRateControlMode(jint code) {
    return (code == 1) ? dvdcore::RateControlMode::CBR : dvdcore::RateControlMode::VBR;
}

}  // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_DvdCore_nativeVersion(JNIEnv* env, jobject /* thiz */) {
    return env->NewStringUTF("libdvdcore 1.1.0_3 (C++17)");
}

JNIEXPORT jlongArray JNICALL
Java_com_example_nativebridge_DvdCore_nativeCalculateCapacity(
    JNIEnv* env,
    jobject /* thiz */,
    jint capacityCode,
    jlong customBytes,
    jdouble totalVideoSeconds,
    jint audioKbps,
    jint subtitleKbps,
    jlong extraAudioZoneBytes,
    jint manualVideoKbps
) {
    const auto cap = dvdcore::calculateCapacity(
        toDiscCap(capacityCode),
        static_cast<int64_t>(customBytes),
        static_cast<double>(totalVideoSeconds),
        static_cast<int>(audioKbps),
        static_cast<int>(subtitleKbps),
        static_cast<int64_t>(extraAudioZoneBytes),
        static_cast<int>(manualVideoKbps)
    );
    jlong outVals[6] = {
        static_cast<jlong>(cap.discBytes),
        static_cast<jlong>(cap.reservedOverheadBytes),
        static_cast<jlong>(cap.availableMediaBytes),
        static_cast<jlong>(cap.estimatedBytes),
        static_cast<jlong>(cap.recommendedVideoKbps),
        static_cast<jlong>(cap.fitsOnDisc ? 1 : 0)
    };
    jlongArray arr = env->NewLongArray(6);
    env->SetLongArrayRegion(arr, 0, 6, outVals);
    return arr;
}

JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_DvdCore_nativeCheckVideoCompliance(
    JNIEnv* env,
    jobject /* thiz */,
    jint tvStdCode,
    jint width,
    jint height,
    jdouble fps,
    jint videoKbps,
    jint audioCodecCode,
    jint audioSampleRateHz,
    jint audioKbps,
    jint audioChannels,
    jint titleCount,
    jint audioTrackCount,
    jint subtitleTrackCount
) {
    dvdcore::VideoComplianceInput in;
    in.standard = toTvStd(tvStdCode);
    in.width = width;
    in.height = height;
    in.fps = fps;
    in.videoKbps = videoKbps;
    in.audioCodec = toAudioCodec(audioCodecCode);
    in.audioSampleRateHz = audioSampleRateHz;
    in.audioKbps = audioKbps;
    in.audioChannels = audioChannels;
    in.titleCount = titleCount;
    in.audioTrackCount = audioTrackCount;
    in.subtitleTrackCount = subtitleTrackCount;

    const auto rep = dvdcore::checkVideoCompliance(in);
    std::ostringstream oss;
    oss << (rep.valid ? "OK" : "ERR") << "\n";
    for (const auto& e : rep.errors) oss << "E:" << e << "\n";
    for (const auto& w : rep.warnings) oss << "W:" << w << "\n";
    return env->NewStringUTF(oss.str().c_str());
}

JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_DvdCore_nativeCheckAudioCompliance(
    JNIEnv* env,
    jobject /* thiz */,
    jint groupCount,
    jint maxTracksInGroup,
    jint sampleRateHz,
    jint bitsPerSample,
    jint channels,
    jint audioCodecCode
) {
    dvdcore::AudioComplianceInput in;
    in.groupCount = groupCount;
    in.maxTracksInGroup = maxTracksInGroup;
    in.sampleRateHz = sampleRateHz;
    in.bitsPerSample = bitsPerSample;
    in.channels = channels;
    in.audioCodec = (audioCodecCode == 1) ? dvdcore::DvdaAudioCodec::MLP : dvdcore::DvdaAudioCodec::LPCM;

    const auto rep = dvdcore::checkAudioCompliance(in);
    const int64_t bps = dvdcore::calculateLpcmBitrateBps(sampleRateHz, bitsPerSample, channels);
    std::ostringstream oss;
    oss << (rep.valid ? "OK" : (rep.hardBlocked ? "BLOCKED" : "ERR")) << "|" << bps << "\n";
    for (const auto& e : rep.errors) oss << "E:" << e << "\n";
    for (const auto& w : rep.warnings) oss << "W:" << w << "\n";
    return env->NewStringUTF(oss.str().c_str());
}

JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_DvdCore_nativeGenerateIntervalChapters(
    JNIEnv* env,
    jobject /* thiz */,
    jlong durationMs,
    jint intervalSeconds
) {
    const auto markers = dvdcore::generateIntervalChapters(
        static_cast<int64_t>(durationMs),
        static_cast<int>(intervalSeconds)
    );
    return env->NewStringUTF(dvdcore::buildChaptersCsv(markers).c_str());
}

JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_DvdCore_nativeBuildForceKeyFrames(
    JNIEnv* env,
    jobject /* thiz */,
    jlongArray millisArray
) {
    const jsize n = env->GetArrayLength(millisArray);
    std::vector<jlong> buf(static_cast<size_t>(n));
    if (n > 0) {
        env->GetLongArrayRegion(millisArray, 0, n, buf.data());
    }
    std::vector<dvdcore::ChapterMarker> markers;
    for (jsize i = 0; i < n; ++i) {
        markers.push_back(dvdcore::ChapterMarker{static_cast<int64_t>(buf[static_cast<size_t>(i)]), ""});
    }
    return env->NewStringUTF(dvdcore::buildForceKeyFramesExpr(markers).c_str());
}

JNIEXPORT jobjectArray JNICALL
Java_com_example_nativebridge_DvdCore_nativeBuildVideoTranscodeArgs(
    JNIEnv* env,
    jobject /* thiz */,
    jstring inputPath,
    jstring outputPath,
    jint tvStdCode,
    jint aspectCode,
    jint videoKbps,
    jint audioCodecCode,
    jint audioKbps,
    jint audioChannels,
    jboolean pulldown23976,
    jboolean palSpeedup4Pct,
    jboolean remuxCopy,
    jstring chaptersCsv,
    jdouble sourceFps,
    jint scanModeCode,
    jboolean deinterlace,
    jint sourceAudioChannels
) {
    dvdcore::TranscodePresetInput in;
    in.inputPath = jstrToStd(env, inputPath);
    in.outputPath = jstrToStd(env, outputPath);
    in.standard = toTvStd(tvStdCode);
    in.aspect = toAspect(aspectCode);
    in.videoKbps = videoKbps;
    in.audioCodec = toAudioCodec(audioCodecCode);
    in.audioKbps = audioKbps;
    in.audioChannels = audioChannels;
    in.sourceAudioChannels = sourceAudioChannels;
    in.sourceFps = static_cast<double>(sourceFps);
    in.scanMode = toScanMode(scanModeCode);
    in.deinterlace = (deinterlace == JNI_TRUE);
    in.pulldown23976 = (pulldown23976 == JNI_TRUE);
    in.palSpeedup4Pct = (palSpeedup4Pct == JNI_TRUE);
    in.remuxCopy = (remuxCopy == JNI_TRUE);
    in.chaptersCommaSeparated = jstrToStd(env, chaptersCsv);

    return vecToJStringArray(env, dvdcore::buildVideoTranscodeArgs(in));
}

JNIEXPORT jobjectArray JNICALL
Java_com_example_nativebridge_DvdCore_nativeBuildDvdaWavArgs(
    JNIEnv* env,
    jobject /* thiz */,
    jstring inputPath,
    jstring outputWavPath,
    jint sampleRateHz,
    jint bitsPerSample,
    jint channels
) {
    return vecToJStringArray(
        env,
        dvdcore::buildDvdaWavConvertArgs(
            jstrToStd(env, inputPath),
            jstrToStd(env, outputWavPath),
            sampleRateHz,
            bitsPerSample,
            channels
        )
    );
}

JNIEXPORT jobjectArray JNICALL
Java_com_example_nativebridge_DvdCore_nativeBuildDvdaMlpArgs(
    JNIEnv* env,
    jobject /* thiz */,
    jstring inputPath,
    jstring outputMlpPath,
    jint sampleRateHz,
    jint bitsPerSample,
    jint channels,
    jint restartIntervalFrames,
    jboolean lossyFallback,
    jint sourceChannels
) {
    return vecToJStringArray(
        env,
        dvdcore::buildDvdaMlpEncodeArgs(
            jstrToStd(env, inputPath),
            jstrToStd(env, outputMlpPath),
            sampleRateHz,
            bitsPerSample,
            channels,
            restartIntervalFrames,
            lossyFallback == JNI_TRUE,
            sourceChannels
        )
    );
}

JNIEXPORT jobjectArray JNICALL
Java_com_example_nativebridge_DvdCore_nativeBuildStandaloneConvertArgs(
    JNIEnv* env,
    jobject /* thiz */,
    jstring presetId,
    jstring inputPath,
    jstring outputPath,
    jint tvStdCode
) {
    return vecToJStringArray(
        env,
        dvdcore::buildStandaloneConvertArgs(
            jstrToStd(env, presetId),
            jstrToStd(env, inputPath),
            jstrToStd(env, outputPath),
            toTvStd(tvStdCode)
        )
    );
}

JNIEXPORT jobjectArray JNICALL
Java_com_example_nativebridge_DvdCore_nativeBuildSlideshowArgs(
    JNIEnv* env,
    jobject /* thiz */,
    jstring concatListPath,
    jstring audioPath,
    jstring outputMpgPath,
    jint tvStdCode,
    jint aspectCode,
    jint videoKbps,
    jdouble totalSeconds
) {
    return vecToJStringArray(
        env,
        dvdcore::buildSlideshowConcatArgs(
            jstrToStd(env, concatListPath),
            jstrToStd(env, audioPath),
            jstrToStd(env, outputMpgPath),
            toTvStd(tvStdCode),
            toAspect(aspectCode),
            videoKbps,
            static_cast<double>(totalSeconds)
        )
    );
}

JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_DvdCore_nativeGenerateDvdAuthorXml(
    JNIEnv* env,
    jobject /* thiz */,
    jstring destDir,
    jint tvStdCode,
    jint aspectCode,
    jint audioCodecCode,
    jstring menuMpgPath,
    jobjectArray titleVobPaths,
    jobjectArray titleChaptersCsv,
    jobjectArray titleAudioLangsPipe,
    jobjectArray titleSubLangsPipe,
    jobjectArray buttonNames,
    jintArray buttonTargets,
    jintArray buttonRectsFlat
) {
    dvdcore::DvdAuthorXmlInput in;
    in.destDir = jstrToStd(env, destDir);
    in.standard = toTvStd(tvStdCode);
    in.aspect = toAspect(aspectCode);
    in.audioCodec = toAudioCodec(audioCodecCode);
    in.menuMpgPath = jstrToStd(env, menuMpgPath);

    const jsize nTitles = env->GetArrayLength(titleVobPaths);
    for (jsize i = 0; i < nTitles; ++i) {
        dvdcore::TitleXmlSpec spec;
        auto jVob = static_cast<jstring>(env->GetObjectArrayElement(titleVobPaths, i));
        auto jChap = static_cast<jstring>(env->GetObjectArrayElement(titleChaptersCsv, i));
        auto jAud = static_cast<jstring>(env->GetObjectArrayElement(titleAudioLangsPipe, i));
        auto jSub = static_cast<jstring>(env->GetObjectArrayElement(titleSubLangsPipe, i));
        spec.vobPath = jstrToStd(env, jVob);
        spec.chapters = jstrToStd(env, jChap);
        spec.audioLangs = splitPipe(jstrToStd(env, jAud));
        spec.subLangs = splitPipe(jstrToStd(env, jSub));
        env->DeleteLocalRef(jVob);
        env->DeleteLocalRef(jChap);
        env->DeleteLocalRef(jAud);
        env->DeleteLocalRef(jSub);
        in.titles.push_back(spec);
    }

    if (buttonNames != nullptr && buttonTargets != nullptr && buttonRectsFlat != nullptr) {
        const jsize nBtns = env->GetArrayLength(buttonNames);
        std::vector<jint> targets(static_cast<size_t>(nBtns));
        std::vector<jint> rects(static_cast<size_t>(nBtns) * 4);
        if (nBtns > 0) {
            env->GetIntArrayRegion(buttonTargets, 0, nBtns, targets.data());
            env->GetIntArrayRegion(buttonRectsFlat, 0, nBtns * 4, rects.data());
        }
        for (jsize i = 0; i < nBtns; ++i) {
            auto jName = static_cast<jstring>(env->GetObjectArrayElement(buttonNames, i));
            dvdcore::MenuButtonSpec b;
            b.name = jstrToStd(env, jName);
            b.targetTitle = targets[static_cast<size_t>(i)];
            b.x0 = rects[static_cast<size_t>(i) * 4 + 0];
            b.y0 = rects[static_cast<size_t>(i) * 4 + 1];
            b.x1 = rects[static_cast<size_t>(i) * 4 + 2];
            b.y1 = rects[static_cast<size_t>(i) * 4 + 3];
            env->DeleteLocalRef(jName);
            in.menuButtons.push_back(b);
        }
    }

    return env->NewStringUTF(dvdcore::generateDvdAuthorXml(in).c_str());
}

JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_DvdCore_nativeGenerateMenuSpumuxXml(
    JNIEnv* env,
    jobject /* thiz */,
    jint tvStdCode,
    jstring highlightPngPath,
    jstring selectPngPath,
    jobjectArray buttonNames,
    jintArray buttonRectsFlat
) {
    std::vector<dvdcore::MenuButtonSpec> buttons;
    if (buttonNames != nullptr && buttonRectsFlat != nullptr) {
        const jsize nBtns = env->GetArrayLength(buttonNames);
        std::vector<jint> rects(static_cast<size_t>(nBtns) * 4);
        if (nBtns > 0) {
            env->GetIntArrayRegion(buttonRectsFlat, 0, nBtns * 4, rects.data());
        }
        for (jsize i = 0; i < nBtns; ++i) {
            auto jName = static_cast<jstring>(env->GetObjectArrayElement(buttonNames, i));
            dvdcore::MenuButtonSpec b;
            b.name = jstrToStd(env, jName);
            b.x0 = rects[static_cast<size_t>(i) * 4 + 0];
            b.y0 = rects[static_cast<size_t>(i) * 4 + 1];
            b.x1 = rects[static_cast<size_t>(i) * 4 + 2];
            b.y1 = rects[static_cast<size_t>(i) * 4 + 3];
            env->DeleteLocalRef(jName);
            buttons.push_back(b);
        }
    }
    return env->NewStringUTF(
        dvdcore::generateMenuSpumuxXml(
            toTvStd(tvStdCode),
            jstrToStd(env, highlightPngPath),
            jstrToStd(env, selectPngPath),
            buttons
        ).c_str()
    );
}

JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_DvdCore_nativeGenerateSubtitleSpumuxXml(
    JNIEnv* env,
    jobject /* thiz */,
    jint tvStdCode,
    jlongArray startMsArray,
    jlongArray endMsArray,
    jobjectArray pngPaths
) {
    const jsize n = env->GetArrayLength(pngPaths);
    std::vector<jlong> starts(static_cast<size_t>(n));
    std::vector<jlong> ends(static_cast<size_t>(n));
    if (n > 0) {
        env->GetLongArrayRegion(startMsArray, 0, n, starts.data());
        env->GetLongArrayRegion(endMsArray, 0, n, ends.data());
    }
    std::vector<dvdcore::SpuSubtitleFrame> frames;
    frames.reserve(static_cast<size_t>(n));
    for (jsize i = 0; i < n; ++i) {
        auto jPath = static_cast<jstring>(env->GetObjectArrayElement(pngPaths, i));
        frames.push_back(dvdcore::SpuSubtitleFrame{
            static_cast<int64_t>(starts[static_cast<size_t>(i)]),
            static_cast<int64_t>(ends[static_cast<size_t>(i)]),
            jstrToStd(env, jPath)
        });
        env->DeleteLocalRef(jPath);
    }
    return env->NewStringUTF(dvdcore::generateSubtitleSpumuxXml(toTvStd(tvStdCode), frames).c_str());
}

JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_DvdCore_nativeBuildVideoFitFilter(
    JNIEnv* env,
    jobject /* thiz */,
    jint tvStdCode,
    jint aspectCode,
    jint fitModeCode
) {
    return env->NewStringUTF(
        dvdcore::buildVideoFitFilter(toTvStd(tvStdCode), toAspect(aspectCode), toFitMode(fitModeCode)).c_str()
    );
}

JNIEXPORT jobjectArray JNICALL
Java_com_example_nativebridge_DvdCore_nativeBuildVideoTranscodeMultiAudioArgs(
    JNIEnv* env,
    jobject /* thiz */,
    jstring inputPath,
    jstring outputPath,
    jint tvStdCode,
    jint aspectCode,
    jint fitModeCode,
    jint videoKbps,
    jboolean pulldown23976,
    jboolean palSpeedup4Pct,
    jboolean remuxCopy,
    jstring chaptersCsv,
    jdouble sourceFps,
    jint scanModeCode,
    jboolean deinterlace,
    jintArray streamSourceIndices,
    jintArray streamCodecCodes,
    jintArray streamBitratesKbps,
    jintArray streamChannels,
    jintArray streamSourceChannels,
    jintArray streamSampleRates,
    jintArray streamDelaysMs,
    jobjectArray streamLangs
) {
    dvdcore::TranscodePresetInput in;
    in.inputPath = jstrToStd(env, inputPath);
    in.outputPath = jstrToStd(env, outputPath);
    in.standard = toTvStd(tvStdCode);
    in.aspect = toAspect(aspectCode);
    in.fitMode = toFitMode(fitModeCode);
    in.videoKbps = videoKbps;
    in.sourceFps = static_cast<double>(sourceFps);
    in.scanMode = toScanMode(scanModeCode);
    in.deinterlace = (deinterlace == JNI_TRUE);
    in.pulldown23976 = (pulldown23976 == JNI_TRUE);
    in.palSpeedup4Pct = (palSpeedup4Pct == JNI_TRUE);
    in.remuxCopy = (remuxCopy == JNI_TRUE);
    in.chaptersCommaSeparated = jstrToStd(env, chaptersCsv);

    const jsize n = (streamCodecCodes != nullptr) ? env->GetArrayLength(streamCodecCodes) : 0;
    if (n > 0) {
        std::vector<jint> srcIdx(static_cast<size_t>(n), 0);
        std::vector<jint> codecs(static_cast<size_t>(n), 0);
        std::vector<jint> bitrates(static_cast<size_t>(n), 224);
        std::vector<jint> chs(static_cast<size_t>(n), 2);
        std::vector<jint> srcChs(static_cast<size_t>(n), 2);
        std::vector<jint> srs(static_cast<size_t>(n), 48000);
        std::vector<jint> delays(static_cast<size_t>(n), 0);
        if (streamSourceIndices) env->GetIntArrayRegion(streamSourceIndices, 0, n, srcIdx.data());
        env->GetIntArrayRegion(streamCodecCodes, 0, n, codecs.data());
        if (streamBitratesKbps) env->GetIntArrayRegion(streamBitratesKbps, 0, n, bitrates.data());
        if (streamChannels) env->GetIntArrayRegion(streamChannels, 0, n, chs.data());
        if (streamSourceChannels) env->GetIntArrayRegion(streamSourceChannels, 0, n, srcChs.data());
        if (streamSampleRates) env->GetIntArrayRegion(streamSampleRates, 0, n, srs.data());
        if (streamDelaysMs) env->GetIntArrayRegion(streamDelaysMs, 0, n, delays.data());

        for (jsize i = 0; i < n; ++i) {
            dvdcore::AudioStreamPreset s;
            s.sourceStreamIndex = srcIdx[static_cast<size_t>(i)];
            s.codec = toAudioCodec(codecs[static_cast<size_t>(i)]);
            s.bitrateKbps = bitrates[static_cast<size_t>(i)];
            s.channels = chs[static_cast<size_t>(i)];
            s.sourceChannels = srcChs[static_cast<size_t>(i)];
            s.sampleRateHz = srs[static_cast<size_t>(i)];
            s.delayMs = delays[static_cast<size_t>(i)];
            if (streamLangs != nullptr && i < env->GetArrayLength(streamLangs)) {
                auto jLang = static_cast<jstring>(env->GetObjectArrayElement(streamLangs, i));
                s.language = jstrToStd(env, jLang);
                env->DeleteLocalRef(jLang);
            }
            s.isDefault = (i == 0);
            in.audioStreams.push_back(s);
        }
        in.audioCodec = in.audioStreams[0].codec;
        in.audioKbps = in.audioStreams[0].bitrateKbps;
        in.audioChannels = in.audioStreams[0].channels;
        in.sourceAudioChannels = in.audioStreams[0].sourceChannels;
    }

    return vecToJStringArray(env, dvdcore::buildVideoTranscodeArgs(in));
}

JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_DvdCore_nativeGenerateDvdAuthorXmlEx(
    JNIEnv* env,
    jobject /* thiz */,
    jstring destDir,
    jint tvStdCode,
    jint aspectCode,
    jint audioCodecCode,
    jstring menuMpgPath,
    jobjectArray titleVobPaths,
    jobjectArray titleChaptersCsv,
    jobjectArray titleAudioLangsPipe,
    jobjectArray titleAudioCodecsPipe,
    jobjectArray titleSubLangsPipe,
    jobjectArray buttonNames,
    jintArray buttonTargets,
    jintArray buttonRectsFlat
) {
    dvdcore::DvdAuthorXmlInput in;
    in.destDir = jstrToStd(env, destDir);
    in.standard = toTvStd(tvStdCode);
    in.aspect = toAspect(aspectCode);
    in.audioCodec = toAudioCodec(audioCodecCode);
    in.menuMpgPath = jstrToStd(env, menuMpgPath);

    const jsize nTitles = env->GetArrayLength(titleVobPaths);
    for (jsize i = 0; i < nTitles; ++i) {
        dvdcore::TitleXmlSpec spec;
        auto jVob = static_cast<jstring>(env->GetObjectArrayElement(titleVobPaths, i));
        auto jChap = static_cast<jstring>(env->GetObjectArrayElement(titleChaptersCsv, i));
        auto jAud = static_cast<jstring>(env->GetObjectArrayElement(titleAudioLangsPipe, i));
        auto jAudC = static_cast<jstring>(env->GetObjectArrayElement(titleAudioCodecsPipe, i));
        auto jSub = static_cast<jstring>(env->GetObjectArrayElement(titleSubLangsPipe, i));
        spec.vobPath = jstrToStd(env, jVob);
        spec.chapters = jstrToStd(env, jChap);
        spec.audioLangs = splitPipeKeepEmpty(jstrToStd(env, jAud));
        const auto codecTokens = splitPipeKeepEmpty(jstrToStd(env, jAudC));
        for (const auto& tok : codecTokens) {
            if (!tok.empty()) {
                spec.audioCodecs.push_back(toAudioCodec(std::atoi(tok.c_str())));
            }
        }
        spec.subLangs = splitPipeKeepEmpty(jstrToStd(env, jSub));
        env->DeleteLocalRef(jVob);
        env->DeleteLocalRef(jChap);
        env->DeleteLocalRef(jAud);
        env->DeleteLocalRef(jAudC);
        env->DeleteLocalRef(jSub);
        in.titles.push_back(spec);
    }

    if (buttonNames != nullptr && buttonTargets != nullptr && buttonRectsFlat != nullptr) {
        const jsize nBtns = env->GetArrayLength(buttonNames);
        std::vector<jint> targets(static_cast<size_t>(nBtns));
        std::vector<jint> rects(static_cast<size_t>(nBtns) * 4);
        if (nBtns > 0) {
            env->GetIntArrayRegion(buttonTargets, 0, nBtns, targets.data());
            env->GetIntArrayRegion(buttonRectsFlat, 0, nBtns * 4, rects.data());
        }
        for (jsize i = 0; i < nBtns; ++i) {
            auto jName = static_cast<jstring>(env->GetObjectArrayElement(buttonNames, i));
            dvdcore::MenuButtonSpec b;
            b.name = jstrToStd(env, jName);
            b.targetTitle = targets[static_cast<size_t>(i)];
            b.x0 = rects[static_cast<size_t>(i) * 4 + 0];
            b.y0 = rects[static_cast<size_t>(i) * 4 + 1];
            b.x1 = rects[static_cast<size_t>(i) * 4 + 2];
            b.y1 = rects[static_cast<size_t>(i) * 4 + 3];
            env->DeleteLocalRef(jName);
            in.menuButtons.push_back(b);
        }
    }

    return env->NewStringUTF(dvdcore::generateDvdAuthorXml(in).c_str());
}

JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_DvdCore_nativeGenerateSubtitleSpumuxXmlEx(
    JNIEnv* env,
    jobject /* thiz */,
    jint tvStdCode,
    jlongArray startMsArray,
    jlongArray endMsArray,
    jobjectArray pngPaths,
    jbooleanArray forceFlags
) {
    const jsize n = env->GetArrayLength(pngPaths);
    std::vector<jlong> starts(static_cast<size_t>(n));
    std::vector<jlong> ends(static_cast<size_t>(n));
    std::vector<jboolean> forces(static_cast<size_t>(n), JNI_FALSE);
    if (n > 0) {
        env->GetLongArrayRegion(startMsArray, 0, n, starts.data());
        env->GetLongArrayRegion(endMsArray, 0, n, ends.data());
        if (forceFlags != nullptr) {
            env->GetBooleanArrayRegion(forceFlags, 0, n, forces.data());
        }
    }
    std::vector<dvdcore::SpuSubtitleFrame> frames;
    frames.reserve(static_cast<size_t>(n));
    for (jsize i = 0; i < n; ++i) {
        auto jPath = static_cast<jstring>(env->GetObjectArrayElement(pngPaths, i));
        frames.push_back(dvdcore::SpuSubtitleFrame{
            static_cast<int64_t>(starts[static_cast<size_t>(i)]),
            static_cast<int64_t>(ends[static_cast<size_t>(i)]),
            jstrToStd(env, jPath),
            forces[static_cast<size_t>(i)] == JNI_TRUE
        });
        env->DeleteLocalRef(jPath);
    }
    return env->NewStringUTF(dvdcore::generateSubtitleSpumuxXml(toTvStd(tvStdCode), frames).c_str());
}

JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_DvdCore_nativeBuildVideoFitFilterEx(
    JNIEnv* env,
    jobject /* thiz */,
    jint tvStdCode,
    jint aspectCode,
    jint fitModeCode,
    jint resolutionProfileCode
) {
    return env->NewStringUTF(
        dvdcore::buildVideoFitFilter(
            toTvStd(tvStdCode),
            toAspect(aspectCode),
            toFitMode(fitModeCode),
            toResolutionProfile(resolutionProfileCode)
        ).c_str()
    );
}

JNIEXPORT jobjectArray JNICALL
Java_com_example_nativebridge_DvdCore_nativeBuildVideoTranscodeConfiguredArgs(
    JNIEnv* env,
    jobject /* thiz */,
    jstring inputPath,
    jstring outputPath,
    jint tvStdCode,
    jint aspectCode,
    jint fitModeCode,
    jint resolutionProfileCode,
    jint videoKbps,
    jint rateControlCode,
    jint minBitrateKbps,
    jint maxBitrateKbps,
    jint bufsizeKbps,
    jint passNumber,
    jstring passLogPrefix,
    jboolean pulldown23976,
    jboolean palSpeedup4Pct,
    jboolean remuxCopy,
    jstring chaptersCsv,
    jdouble sourceFps,
    jint scanModeCode,
    jboolean deinterlace,
    jboolean audioNormalize,
    jintArray streamSourceIndices,
    jintArray streamCodecCodes,
    jintArray streamBitratesKbps,
    jintArray streamChannels,
    jintArray streamSourceChannels,
    jintArray streamSampleRates,
    jintArray streamDelaysMs,
    jobjectArray streamLangs
) {
    dvdcore::TranscodePresetInput in;
    in.inputPath = jstrToStd(env, inputPath);
    in.outputPath = jstrToStd(env, outputPath);
    in.standard = toTvStd(tvStdCode);
    in.aspect = toAspect(aspectCode);
    in.fitMode = toFitMode(fitModeCode);
    in.resolutionProfile = toResolutionProfile(resolutionProfileCode);
    in.videoKbps = videoKbps;
    in.rateControl = toRateControlMode(rateControlCode);
    in.minBitrateKbps = minBitrateKbps;
    in.maxBitrateKbps = maxBitrateKbps;
    in.bufsizeKbps = bufsizeKbps;
    in.passNumber = passNumber;
    in.passLogPrefix = jstrToStd(env, passLogPrefix);
    in.sourceFps = static_cast<double>(sourceFps);
    in.scanMode = toScanMode(scanModeCode);
    in.deinterlace = (deinterlace == JNI_TRUE);
    in.audioNormalize = (audioNormalize == JNI_TRUE);
    in.pulldown23976 = (pulldown23976 == JNI_TRUE);
    in.palSpeedup4Pct = (palSpeedup4Pct == JNI_TRUE);
    in.remuxCopy = (remuxCopy == JNI_TRUE);
    in.chaptersCommaSeparated = jstrToStd(env, chaptersCsv);

    const jsize n = (streamCodecCodes != nullptr) ? env->GetArrayLength(streamCodecCodes) : 0;
    if (n > 0) {
        std::vector<jint> srcIdx(static_cast<size_t>(n), 0);
        std::vector<jint> codecs(static_cast<size_t>(n), 0);
        std::vector<jint> bitrates(static_cast<size_t>(n), 224);
        std::vector<jint> chs(static_cast<size_t>(n), 2);
        std::vector<jint> srcChs(static_cast<size_t>(n), 2);
        std::vector<jint> srs(static_cast<size_t>(n), 48000);
        std::vector<jint> delays(static_cast<size_t>(n), 0);
        if (streamSourceIndices) env->GetIntArrayRegion(streamSourceIndices, 0, n, srcIdx.data());
        env->GetIntArrayRegion(streamCodecCodes, 0, n, codecs.data());
        if (streamBitratesKbps) env->GetIntArrayRegion(streamBitratesKbps, 0, n, bitrates.data());
        if (streamChannels) env->GetIntArrayRegion(streamChannels, 0, n, chs.data());
        if (streamSourceChannels) env->GetIntArrayRegion(streamSourceChannels, 0, n, srcChs.data());
        if (streamSampleRates) env->GetIntArrayRegion(streamSampleRates, 0, n, srs.data());
        if (streamDelaysMs) env->GetIntArrayRegion(streamDelaysMs, 0, n, delays.data());

        for (jsize i = 0; i < n; ++i) {
            dvdcore::AudioStreamPreset s;
            s.sourceStreamIndex = srcIdx[static_cast<size_t>(i)];
            s.codec = toAudioCodec(codecs[static_cast<size_t>(i)]);
            s.bitrateKbps = bitrates[static_cast<size_t>(i)];
            s.channels = chs[static_cast<size_t>(i)];
            s.sourceChannels = srcChs[static_cast<size_t>(i)];
            s.sampleRateHz = srs[static_cast<size_t>(i)];
            s.delayMs = delays[static_cast<size_t>(i)];
            if (streamLangs != nullptr && i < env->GetArrayLength(streamLangs)) {
                auto jLang = static_cast<jstring>(env->GetObjectArrayElement(streamLangs, i));
                s.language = jstrToStd(env, jLang);
                env->DeleteLocalRef(jLang);
            }
            s.isDefault = (i == 0);
            in.audioStreams.push_back(s);
        }
        in.audioCodec = in.audioStreams[0].codec;
        in.audioKbps = in.audioStreams[0].bitrateKbps;
        in.audioChannels = in.audioStreams[0].channels;
        in.sourceAudioChannels = in.audioStreams[0].sourceChannels;
    }

    return vecToJStringArray(env, dvdcore::buildVideoTranscodeArgs(in));
}

}  // extern "C"
