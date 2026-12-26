#include "dvd_engine.h"

namespace dvdstudio {

void ProgressTracker::reset() {
    percent_.store(0);
    cancel_.store(false);
    stage_ = "Initialized";
}

void ProgressTracker::update(int percent, const std::string& stage) {
    percent_.store(percent < 0 ? 0 : (percent > 100 ? 100 : percent));
    stage_ = stage;
}

void ProgressTracker::requestCancel() {
    cancel_.store(true);
}

bool ProgressTracker::isCancelRequested() const {
    return cancel_.load();
}

int ProgressTracker::getPercent() const {
    return percent_.load();
}

std::string ProgressTracker::getStage() const {
    return stage_;
}

} // namespace dvdstudio
