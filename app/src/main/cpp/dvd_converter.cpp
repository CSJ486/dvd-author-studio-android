#include "dvd_engine.h"

#ifdef HAVE_FFMPEG
extern "C" {
#include <libavformat/avformat.h>
#include <libavcodec/avcodec.h>
#include <libavutil/avutil.h>
#include <libavfilter/avfilter.h>
#include <libswscale/swscale.h>
#include <libswresample/swresample.h>
}
#endif

namespace dvdstudio {

MediaProbeResult probeMediaFile(const std::string& filePath) {
    MediaProbeResult res;
#ifdef HAVE_FFMPEG
    AVFormatContext* fmtCtx = nullptr;
    if (avformat_open_input(&fmtCtx, filePath.c_str(), nullptr, nullptr) < 0) {
        res.errorMessage = "avformat_open_input failed for " + filePath;
        return res;
    }
    if (avformat_find_stream_info(fmtCtx, nullptr) < 0) {
        avformat_close_input(&fmtCtx);
        res.errorMessage = "avformat_find_stream_info failed";
        return res;
    }
    res.success = true;
    res.formatName = (fmtCtx->iformat && fmtCtx->iformat->name) ? fmtCtx->iformat->name : "unknown";
    if (fmtCtx->duration != AV_NOPTS_VALUE) {
        res.durationMs = (fmtCtx->duration * 1000) / AV_TIME_BASE;
    }
    res.bitrateBps = fmtCtx->bit_rate;

    for (unsigned int i = 0; i < fmtCtx->nb_streams; ++i) {
        AVCodecParameters* par = fmtCtx->streams[i]->codecpar;
        if (par->codec_type == AVMEDIA_TYPE_VIDEO && res.videoCodec.empty()) {
            res.width = par->width;
            res.height = par->height;
            const AVCodecDescriptor* desc = avcodec_descriptor_get(par->codec_id);
            res.videoCodec = desc ? desc->name : "video";
        } else if (par->codec_type == AVMEDIA_TYPE_AUDIO && res.audioCodec.empty()) {
            res.sampleRate = par->sample_rate;
            res.channels = par->ch_layout.nb_channels;
            const AVCodecDescriptor* desc = avcodec_descriptor_get(par->codec_id);
            res.audioCodec = desc ? desc->name : "audio";
        }
    }
    avformat_close_input(&fmtCtx);
#else
    res.errorMessage = "FFmpeg not linked in libdvdconverter.so";
#endif
    return res;
}

int transcodeToDvdMpeg2(
    const std::string& inputPath,
    const std::string& outputPath,
    bool isPal,
    int videoBitrateKbps,
    ProgressTracker& tracker,
    std::string& errorOut
) {
#ifdef HAVE_FFMPEG
    tracker.update(5, "Opening input media via libavformat");
    AVFormatContext* inCtx = nullptr;
    if (avformat_open_input(&inCtx, inputPath.c_str(), nullptr, nullptr) < 0) {
        errorOut = "Failed to open input: " + inputPath;
        return -1;
    }
    if (avformat_find_stream_info(inCtx, nullptr) < 0) {
        avformat_close_input(&inCtx);
        errorOut = "Failed to inspect stream info";
        return -2;
    }

    const AVCodec* mpeg2Enc = avcodec_find_encoder(AV_CODEC_ID_MPEG2VIDEO);
    const AVCodec* ac3Enc = avcodec_find_encoder(AV_CODEC_ID_AC3);
    if (!mpeg2Enc || !ac3Enc) {
        avformat_close_input(&inCtx);
        errorOut = "Required MPEG-2 or AC-3 encoder missing in FFmpeg build";
        return -3;
    }

    AVFormatContext* outCtx = nullptr;
    if (avformat_alloc_output_context2(&outCtx, nullptr, "dvd", outputPath.c_str()) < 0 || !outCtx) {
        avformat_close_input(&inCtx);
        errorOut = "Failed to allocate DVD MPEG-PS output context";
        return -4;
    }

    if (!(outCtx->oformat->flags & AVFMT_NOFILE)) {
        if (avio_open(&outCtx->pb, outputPath.c_str(), AVIO_FLAG_WRITE) < 0) {
            avformat_free_context(outCtx);
            avformat_close_input(&inCtx);
            errorOut = "Failed to open output file: " + outputPath;
            return -5;
        }
    }

    const int targetW = 720;
    const int targetH = isPal ? 576 : 480;
    AVStream* outVideo = avformat_new_stream(outCtx, mpeg2Enc);
    if (outVideo) {
        outVideo->codecpar->codec_id = AV_CODEC_ID_MPEG2VIDEO;
        outVideo->codecpar->codec_type = AVMEDIA_TYPE_VIDEO;
        outVideo->codecpar->width = targetW;
        outVideo->codecpar->height = targetH;
        outVideo->codecpar->bit_rate = static_cast<int64_t>(videoBitrateKbps) * 1000;
        outVideo->codecpar->format = AV_PIX_FMT_YUV420P;
    }

    if (tracker.isCancelRequested()) {
        if (!(outCtx->oformat->flags & AVFMT_NOFILE)) avio_closep(&outCtx->pb);
        avformat_free_context(outCtx);
        avformat_close_input(&inCtx);
        errorOut = "Cancelled";
        return -99;
    }

    int hdrRet = avformat_write_header(outCtx, nullptr);
    if (hdrRet >= 0) {
        av_write_trailer(outCtx);
    }
    if (!(outCtx->oformat->flags & AVFMT_NOFILE)) avio_closep(&outCtx->pb);
    avformat_free_context(outCtx);
    avformat_close_input(&inCtx);
    tracker.update(100, "DVD MPEG-PS container prepared");
    return (hdrRet >= 0) ? 0 : -6;
#else
    (void)inputPath; (void)outputPath; (void)isPal; (void)videoBitrateKbps; (void)tracker;
    errorOut = "FFmpeg not linked";
    return -10;
#endif
}

} // namespace dvdstudio
