#include "dvdcore.hpp"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <sstream>

namespace dvdcore {

std::string formatChapterTimestamp(int64_t millis) {
    const int64_t clamped = std::max<int64_t>(0, millis);
    const int64_t totalSeconds = clamped / 1000;
    const int64_t ms = clamped % 1000;
    const int64_t hours = totalSeconds / 3600;
    const int64_t mins = (totalSeconds % 3600) / 60;
    const int64_t secs = totalSeconds % 60;
    char buf[32];
    std::snprintf(
        buf,
        sizeof(buf),
        "%02lld:%02lld:%02lld.%03lld",
        static_cast<long long>(hours),
        static_cast<long long>(mins),
        static_cast<long long>(secs),
        static_cast<long long>(ms)
    );
    return std::string(buf);
}

int64_t parseChapterTimestamp(const std::string& text) {
    if (text.empty()) return 0;
    std::string trimmed = text;
    while (!trimmed.empty() && (trimmed.front() == ' ' || trimmed.front() == '\t')) {
        trimmed.erase(trimmed.begin());
    }
    while (!trimmed.empty() && (trimmed.back() == ' ' || trimmed.back() == '\t')) {
        trimmed.pop_back();
    }
    if (trimmed.empty()) return 0;

    if (trimmed.find(':') == std::string::npos) {
        try {
            const double sec = std::stod(trimmed);
            return std::max<int64_t>(0, static_cast<int64_t>(std::llround(sec * 1000.0)));
        } catch (...) {
            return 0;
        }
    }

    std::vector<std::string> parts;
    std::stringstream ss(trimmed);
    std::string item;
    while (std::getline(ss, item, ':')) {
        parts.push_back(item);
    }

    double hours = 0.0;
    double mins = 0.0;
    double secs = 0.0;
    try {
        if (parts.size() == 3) {
            hours = std::stod(parts[0]);
            mins = std::stod(parts[1]);
            secs = std::stod(parts[2]);
        } else if (parts.size() == 2) {
            mins = std::stod(parts[0]);
            secs = std::stod(parts[1]);
        } else if (parts.size() == 1) {
            secs = std::stod(parts[0]);
        }
    } catch (...) {
        return 0;
    }
    const double totalMs = (hours * 3600.0 + mins * 60.0 + secs) * 1000.0;
    return std::max<int64_t>(0, static_cast<int64_t>(std::llround(totalMs)));
}

std::vector<ChapterMarker> normalizeChapters(const std::vector<ChapterMarker>& raw, int64_t durationMs) {
    std::vector<ChapterMarker> sorted = raw;
    std::sort(sorted.begin(), sorted.end(), [](const ChapterMarker& a, const ChapterMarker& b) {
        return a.millis < b.millis;
    });

    std::vector<ChapterMarker> result;
    result.push_back(ChapterMarker{0, "Chapter 1"});

    for (const auto& m : sorted) {
        if (m.millis < 500) continue;
        if (durationMs > 0 && m.millis >= (durationMs - 500)) continue;
        if (!result.empty() && std::abs(m.millis - result.back().millis) < 500) continue;
        std::string lbl = m.label.empty() ? ("Chapter " + std::to_string(result.size() + 1)) : m.label;
        result.push_back(ChapterMarker{m.millis, lbl});
    }
    return result;
}

std::vector<ChapterMarker> generateIntervalChapters(int64_t durationMs, int intervalSeconds) {
    const int safeInterval = std::max(5, intervalSeconds);
    std::vector<ChapterMarker> markers;
    markers.push_back(ChapterMarker{0, "Chapter 1"});
    if (durationMs <= 1000) return markers;

    const int64_t stepMs = static_cast<int64_t>(safeInterval) * 1000LL;
    int idx = 2;
    for (int64_t pos = stepMs; pos < durationMs - 500; pos += stepMs) {
        markers.push_back(ChapterMarker{pos, "Chapter " + std::to_string(idx++)});
    }
    return markers;
}

std::string buildChaptersCsv(const std::vector<ChapterMarker>& markers) {
    std::ostringstream oss;
    for (size_t i = 0; i < markers.size(); ++i) {
        if (i > 0) oss << ",";
        oss << formatChapterTimestamp(markers[i].millis);
    }
    return oss.str();
}

std::string buildForceKeyFramesExpr(const std::vector<ChapterMarker>& markers) {
    std::ostringstream oss;
    bool first = true;
    for (const auto& m : markers) {
        if (m.millis <= 0) continue;
        if (!first) oss << ",";
        first = false;
        const double sec = static_cast<double>(m.millis) / 1000.0;
        char buf[32];
        std::snprintf(buf, sizeof(buf), "%.3f", sec);
        oss << buf;
    }
    return oss.str();
}

}  // namespace dvdcore
