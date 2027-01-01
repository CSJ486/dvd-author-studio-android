#include "dvdcore.hpp"

#include <cstdio>
#include <sstream>

namespace dvdcore {

std::string xmlEscape(const std::string& s) {
    std::string out;
    out.reserve(s.size() + 16);
    for (char c : s) {
        switch (c) {
            case '&': out += "&amp;"; break;
            case '<': out += "&lt;"; break;
            case '>': out += "&gt;"; break;
            case '"': out += "&quot;"; break;
            case '\'': out += "&apos;"; break;
            default: out.push_back(c); break;
        }
    }
    return out;
}

namespace {
std::string formatMsToSpumux(int64_t millis) {
    if (millis < 0) millis = 0;
    const int64_t totalSec = millis / 1000;
    const int64_t centis = (millis % 1000) / 10;
    const int64_t h = totalSec / 3600;
    const int64_t m = (totalSec % 3600) / 60;
    const int64_t s = totalSec % 60;
    char buf[32];
    std::snprintf(
        buf,
        sizeof(buf),
        "%02lld:%02lld:%02lld.%02lld",
        static_cast<long long>(h),
        static_cast<long long>(m),
        static_cast<long long>(s),
        static_cast<long long>(centis)
    );
    return std::string(buf);
}

std::string codecStr(VideoAudioCodec codec) {
    switch (codec) {
        case VideoAudioCodec::AC3: return "ac3";
        case VideoAudioCodec::MP2: return "mp2";
        case VideoAudioCodec::LPCM: return "pcm";
        case VideoAudioCodec::DCA: return "dts";
    }
    return "ac3";
}
}  // namespace

std::string generateDvdAuthorXml(const DvdAuthorXmlInput& input) {
    const std::string fmt = (input.standard == TvStandard::PAL) ? "pal" : "ntsc";
    const std::string aspect = (input.aspect == AspectRatio::RATIO_16_9) ? "16:9" : "4:3";
    const std::string audFmt = codecStr(input.audioCodec);

    std::ostringstream xml;
    xml << "<dvdauthor dest=\"" << xmlEscape(input.destDir) << "\">\n";
    xml << "  <vmgm>\n";

    if (!input.menuMpgPath.empty() && !input.menuButtons.empty()) {
        xml << "    <menus>\n";
        xml << "      <video format=\"" << fmt << "\" aspect=\"" << aspect << "\"/>\n";
        xml << "      <pgc entry=\"title\">\n";
        xml << "        <vob file=\"" << xmlEscape(input.menuMpgPath) << "\" pause=\"inf\"/>\n";
        for (const auto& btn : input.menuButtons) {
            const int target = (btn.targetTitle >= 1) ? btn.targetTitle : 1;
            xml << "        <button name=\"" << xmlEscape(btn.name) << "\">jump title " << target << ";</button>\n";
        }
        xml << "      </pgc>\n";
        xml << "    </menus>\n";
    } else if (!input.titles.empty()) {
        xml << "    <fpc>jump title 1;</fpc>\n";
    }

    xml << "  </vmgm>\n";

    const size_t count = input.titles.size();
    for (size_t i = 0; i < count; ++i) {
        const auto& title = input.titles[i];
        xml << "  <titleset>\n";
        xml << "    <titles>\n";
        xml << "      <video format=\"" << fmt << "\" aspect=\"" << aspect << "\"/>\n";
        const size_t audioCount = !title.audioLangs.empty()
            ? title.audioLangs.size()
            : (!title.audioCodecs.empty() ? title.audioCodecs.size() : 0);
        if (audioCount == 0) {
            xml << "      <audio format=\"" << audFmt << "\"";
            if (audFmt == "pcm") {
                xml << " quant=\"16bps\" samplerate=\"48khz\"";
            }
            xml << " lang=\"en\"/>\n";
        } else {
            for (size_t aIdx = 0; aIdx < audioCount; ++aIdx) {
                const std::string streamFmt = (aIdx < title.audioCodecs.size())
                    ? codecStr(title.audioCodecs[aIdx])
                    : audFmt;
                const std::string lang = (aIdx < title.audioLangs.size())
                    ? title.audioLangs[aIdx]
                    : "";
                xml << "      <audio format=\"" << streamFmt << "\"";
                if (streamFmt == "pcm") {
                    xml << " quant=\"16bps\" samplerate=\"48khz\"";
                }
                if (!lang.empty()) {
                    xml << " lang=\"" << xmlEscape(lang) << "\"";
                }
                xml << "/>\n";
            }
        }
        for (const auto& subLang : title.subLangs) {
            xml << "      <subpicture";
            if (!subLang.empty()) {
                xml << " lang=\"" << xmlEscape(subLang) << "\"";
            }
            xml << "/>\n";
        }
        xml << "      <pgc>\n";
        xml << "        <vob file=\"" << xmlEscape(title.vobPath) << "\"";
        if (!title.chapters.empty()) {
            xml << " chapters=\"" << xmlEscape(title.chapters) << "\"";
        }
        xml << "/>\n";
        if (i + 1 < count) {
            xml << "        <post>jump title " << (i + 2) << ";</post>\n";
        } else if (!input.menuMpgPath.empty() && !input.menuButtons.empty()) {
            xml << "        <post>call vmgm menu 1;</post>\n";
        } else {
            xml << "        <post>exit;</post>\n";
        }
        xml << "      </pgc>\n";
        xml << "    </titles>\n";
        xml << "  </titleset>\n";
    }

    xml << "</dvdauthor>\n";
    return xml.str();
}

std::string generateMenuSpumuxXml(
    TvStandard standard,
    const std::string& highlightPngPath,
    const std::string& selectPngPath,
    const std::vector<MenuButtonSpec>& buttons
) {
    const std::string fmt = (standard == TvStandard::PAL) ? "PAL" : "NTSC";
    std::ostringstream xml;
    xml << "<subpictures format=\"" << fmt << "\">\n";
    xml << "  <stream>\n";
    xml << "    <spu start=\"00:00:00.00\" force=\"yes\""
        << " highlight=\"" << xmlEscape(highlightPngPath) << "\""
        << " select=\"" << xmlEscape(selectPngPath) << "\">\n";
    for (const auto& b : buttons) {
        xml << "      <button name=\"" << xmlEscape(b.name) << "\""
            << " x0=\"" << b.x0 << "\" y0=\"" << b.y0 << "\""
            << " x1=\"" << b.x1 << "\" y1=\"" << b.y1 << "\"/>\n";
    }
    xml << "    </spu>\n";
    xml << "  </stream>\n";
    xml << "</subpictures>\n";
    return xml.str();
}

std::string generateSubtitleSpumuxXml(
    TvStandard standard,
    const std::vector<SpuSubtitleFrame>& frames
) {
    const std::string fmt = (standard == TvStandard::PAL) ? "PAL" : "NTSC";
    std::ostringstream xml;
    xml << "<subpictures format=\"" << fmt << "\">\n";
    xml << "  <stream>\n";
    for (const auto& f : frames) {
        xml << "    <spu start=\"" << formatMsToSpumux(f.startMs) << "\""
            << " end=\"" << formatMsToSpumux(f.endMs) << "\""
            << " image=\"" << xmlEscape(f.pngPath) << "\""
            << " xoffset=\"0\" yoffset=\"0\"";
        if (f.force) {
            xml << " force=\"yes\"";
        }
        xml << "/>\n";
    }
    xml << "  </stream>\n";
    xml << "</subpictures>\n";
    return xml.str();
}

}  // namespace dvdcore
