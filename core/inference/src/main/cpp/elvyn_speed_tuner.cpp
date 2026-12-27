#include "elvyn_speed_tuner.h"

#include <algorithm>
#include <utility>

namespace elvyn {
namespace {

// More threads must be this much faster to be worth their heat.
constexpr double kWorthMoreThreads = 0.95;

} // namespace

std::vector<CoreSetup> core_setups(int32_t total_cores, int32_t fast_cores, int32_t limit) {
    total_cores = std::max(1, total_cores);
    const int32_t most = limit > 0 ? std::min(limit, total_cores) : total_cores;
    std::vector<CoreSetup> setups;
    if (fast_cores > 0 && fast_cores < total_cores && fast_cores <= most) setups.push_back({fast_cores, true});
    for (const int32_t threads : {2, 4, 6, total_cores}) {
        if (threads > most || (!setups.empty() && threads <= setups.back().threads)) continue;
        setups.push_back({threads, false});
    }
    if (setups.empty()) setups.push_back({most, false});
    return setups;
}

SpeedTuner::SpeedTuner(std::vector<CoreSetup> setups, Pace pace, size_t first)
    : setups_(std::move(setups)), records_(setups_.size()), pace_(pace), active_(std::min(first, setups_.size() - 1)) {
    for (size_t i = 1; i < setups_.size(); ++i) {
        if (setups_[i].threads < setups_[fewest_].threads) fewest_ = i;
    }
}

size_t SpeedTuner::best() const {
    size_t found = fewest_;
    for (size_t i = 0; i < setups_.size(); ++i) {
        if (i == found || !allowed(i) || !records_[i].measured) continue;
        const Record &a = records_[i], &b = records_[found];
        const double needed = setups_[i].threads > setups_[found].threads ? kWorthMoreThreads : 1.0 / kWorthMoreThreads;
        if (!b.measured || a.seconds_per_token < b.seconds_per_token * needed) found = i;
    }
    return found;
}

void SpeedTuner::start(size_t i) {
    settling_ = settling_ || (pace_.settle && i != active_);
    active_ = i;
    trial_tokens_ = 0;
    trial_seconds_ = 0.0;
}

void SpeedTuner::report(size_t tokens, double seconds) {
    if (tokens == 0 || setups_.size() < 2) return;
    if (settling_) {
        settling_ = false;
        return;
    }
    trial_tokens_ += tokens;
    trial_seconds_ += seconds;
    since_check_ += tokens;
    if (trial_tokens_ < pace_.trial) return;

    Record &record = records_[active_];
    const double measured = trial_seconds_ / static_cast<double>(trial_tokens_);
    // Follows a phone that slows down, without jumping at every hiccup.
    record.seconds_per_token = record.measured ? 0.5 * (record.seconds_per_token + measured) : measured;
    record.measured = true;

    for (size_t i = 0; i < setups_.size(); ++i) {
        if (allowed(i) && !records_[i].measured) return start(i);
    }
    const size_t fastest = best();
    if (active_ == fastest && since_check_ >= pace_.check_after) {
        since_check_ = 0;
        for (size_t step = 0; step < setups_.size(); ++step) {
            next_check_ = (next_check_ + 1) % setups_.size();
            // A setup that was less than half as fast is not worth a slow moment in the middle of a reply.
            if (next_check_ != fastest && allowed(next_check_) &&
                records_[next_check_].seconds_per_token < 2.0 * records_[fastest].seconds_per_token) {
                return start(next_check_);
            }
        }
    }
    start(fastest);
}

void SpeedTuner::limit_threads(int32_t limit) {
    if (limit == limit_) return;
    limit_ = limit;
    if (!allowed(active_) || limit == 0) start(best());
}

std::vector<double> SpeedTuner::speeds() const {
    std::vector<double> out;
    for (const Record &r : records_) out.push_back(r.measured && r.seconds_per_token > 0.0 ? 1.0 / r.seconds_per_token : 0.0);
    return out;
}

} // namespace elvyn
