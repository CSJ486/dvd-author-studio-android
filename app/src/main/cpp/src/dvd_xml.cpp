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

struct ResolvedAudioTrack {
    std::string format;
    std::string lang;

    bool operator==(const ResolvedAudioTrack& other) const {
        return format == other.format && lang == other.lang;
    }
};

struct TitlesetGroup {
    std::vector<ResolvedAudioTrack> audios;
    std::vector<std::string> subLangs;
    std::vector<size_t> titleIndices;  // 0-based indices into input.titles
};

std::string generateDvdAuthorXml(const DvdAuthorXmlInput& input) {
    const std::string fmt = (input.standard == TvStandard::PAL) ? "pal" : "ntsc";
    const std::string aspect = (input.aspect == AspectRatio::RATIO_16_9) ? "16:9" : "4:3";
    const std::string audFmt = codecStr(input.audioCodec);
    const bool hasMenu = !input.menuMpgPath.empty() && !input.menuButtons.empty();

    // Group consecutive titles with identical audio/subpicture layouts into one <titleset>.
    // Inside a single <titleset>, local <post>jump title N;</post> works seamlessly (up to 99 PGCs per VTS).
    std::vector<TitlesetGroup> groups;
    std::vector<std::pair<size_t, size_t>> globalToTsLocal(input.titles.size());

    for (size_t i = 0; i < input.titles.size(); ++i) {
        const auto& title = input.titles[i];
        std::vector<ResolvedAudioTrack> resolvedAudios;
        const size_t audioCount = !title.audioLangs.empty()
            ? title.audioLangs.size()
            : (!title.audioCodecs.empty() ? title.audioCodecs.size() : 0);
        if (audioCount == 0) {
            resolvedAudios.push_back({audFmt, "en"});
        } else {
            for (size_t aIdx = 0; aIdx < audioCount; ++aIdx) {
                const std::string streamFmt = (aIdx < title.audioCodecs.size())
                    ? codecStr(title.audioCodecs[aIdx])
                    : audFmt;
                const std::string lang = (aIdx < title.audioLangs.size())
                    ? title.audioLangs[aIdx]
                    : "";
                resolvedAudios.push_back({streamFmt, lang});
            }
        }

        const bool canAppend = !groups.empty() &&
            groups.back().titleIndices.size() < 99 &&
            groups.back().audios == resolvedAudios &&
            groups.back().subLangs == title.subLangs;

        if (!canAppend) {
            groups.push_back(TitlesetGroup{resolvedAudios, title.subLangs, {}});
        }
        const size_t tsIdx = groups.size();  // 1-based titleset number
        const size_t localIdx = groups.back().titleIndices.size() + 1;  // 1-based title within titleset
        groups.back().titleIndices.push_back(i);
        globalToTsLocal[i] = {tsIdx, localIdx};
    }

    const bool multiTitleset = groups.size() > 1;
    const int routerMenuNumber = hasMenu ? 2 : 1;

    std::ostringstream xml;
    xml << "<dvdauthor dest=\"" << xmlEscape(input.destDir) << "\">\n";
    xml << "  <vmgm>\n";

    if (hasMenu) {
        xml << "    <menus>\n";
        xml << "      <video format=\"" << fmt << "\" aspect=\"" << aspect << "\"/>\n";
        xml << "      <pgc entry=\"title\">\n";
        xml << "        <vob file=\"" << xmlEscape(input.menuMpgPath) << "\" pause=\"inf\"/>\n";
        for (const auto& btn : input.menuButtons) {
            int target = (btn.targetTitle >= 1) ? btn.targetTitle : 1;
            if (!input.titles.empty() && static_cast<size_t>(target) > input.titles.size()) {
                target = static_cast<int>(input.titles.size());
            }
            if (multiTitleset && !input.titles.empty()) {
                const auto& loc = globalToTsLocal[static_cast<size_t>(target - 1)];
                xml << "        <button name=\"" << xmlEscape(btn.name) << "\">jump titleset "
                    << loc.first << " title " << loc.second << ";</button>\n";
            } else {
                xml << "        <button name=\"" << xmlEscape(btn.name) << "\">jump title "
                    << target << ";</button>\n";
            }
        }
        xml << "      </pgc>\n";
        if (multiTitleset) {
            xml << "      <pgc>\n";
            xml << "        <pre>\n";
            for (size_t gIdx = 1; gIdx < groups.size(); ++gIdx) {
                const size_t tsNum = gIdx + 1;
                xml << "          if (g0 eq " << tsNum << ") jump titleset " << tsNum << " title 1;\n";
            }
            xml << "          jump menu 1;\n";
            xml << "        </pre>\n";
            xml << "      </pgc>\n";
        }
        xml << "    </menus>\n";
    } else if (!input.titles.empty()) {
        xml << "    <fpc>jump title 1;</fpc>\n";
        if (multiTitleset) {
            xml << "    <menus>\n";
            xml << "      <video format=\"" << fmt << "\" aspect=\"" << aspect << "\"/>\n";
            xml << "      <pgc entry=\"title\">\n";
            xml << "        <pre>\n";
            for (size_t gIdx = 1; gIdx < groups.size(); ++gIdx) {
                const size_t tsNum = gIdx + 1;
                xml << "          if (g0 eq " << tsNum << ") jump titleset " << tsNum << " title 1;\n";
            }
            xml << "          exit;\n";
            xml << "        </pre>\n";
            xml << "      </pgc>\n";
            xml << "    </menus>\n";
        }
    }

    xml << "  </vmgm>\n";

    for (size_t gIdx = 0; gIdx < groups.size(); ++gIdx) {
        const auto& grp = groups[gIdx];
        xml << "  <titleset>\n";
        xml << "    <titles>\n";
        xml << "      <video format=\"" << fmt << "\" aspect=\"" << aspect << "\"/>\n";
        for (const auto& a : grp.audios) {
            xml << "      <audio format=\"" << a.format << "\"";
            if (a.format == "pcm") {
                xml << " quant=\"16bps\" samplerate=\"48khz\"";
            }
            if (!a.lang.empty()) {
                xml << " lang=\"" << xmlEscape(a.lang) << "\"";
            }
            xml << "/>\n";
        }
        for (const auto& subLang : grp.subLangs) {
            xml << "      <subpicture";
            if (!subLang.empty()) {
                xml << " lang=\"" << xmlEscape(subLang) << "\"";
            }
            xml << "/>\n";
        }
        for (size_t localIdx = 0; localIdx < grp.titleIndices.size(); ++localIdx) {
            const auto& title = input.titles[grp.titleIndices[localIdx]];
            xml << "      <pgc>\n";
            xml << "        <vob file=\"" << xmlEscape(title.vobPath) << "\"";
            if (!title.chapters.empty()) {
                xml << " chapters=\"" << xmlEscape(title.chapters) << "\"";
            }
            xml << "/>\n";
            if (localIdx + 1 < grp.titleIndices.size()) {
                // Local jump inside the SAME titleset (1-based within this <titleset>)
                xml << "        <post>jump title " << (localIdx + 2) << ";</post>\n";
            } else if (gIdx + 1 < groups.size()) {
                // Cross-titleset jump routed via VMGM dummy PGC using register g0
                xml << "        <post>g0 = " << (gIdx + 2) << "; call vmgm menu " << routerMenuNumber << ";</post>\n";
            } else if (hasMenu) {
                xml << "        <post>call vmgm menu 1;</post>\n";
            } else {
                xml << "        <post>exit;</post>\n";
            }
            xml << "      </pgc>\n";
        }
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
