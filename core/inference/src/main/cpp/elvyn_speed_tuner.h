#pragma once

#include <cstddef>
#include <cstdint>
#include <vector>

// Finds out, while the model is working, how many processor cores make it fastest.
//
// It cannot be known beforehand. A phone has two kinds of cores, and the memory they share limits all of them, so more
// cores can be slower. It also changes while the phone gets warm. So the first tokens of a reply are written with each
// setup in turn, the fastest one goes on, and the others get another try from time to time. The text does not depend on
// the setup. Free of JNI, Android and llama.cpp: tested on the host in core/inference/src/test/cpp.
namespace elvyn {

struct CoreSetup {
    int32_t threads = 1;
    bool fast_cores_only = false; // one thread on each of the fastest cores

    bool operator==(const CoreSetup &) const = default;
};

// The setups worth trying. `limit` is the most threads allowed; 0 leaves the choice open.
std::vector<CoreSetup> core_setups(int32_t total_cores, int32_t fast_cores, int32_t limit);

class SpeedTuner {
public:
    struct Pace {
        size_t trial;       // tokens of one try
        size_t check_after; // tokens between two later tries of another setup
        bool settle;        // leave out the first piece after a change, while threads wake up and move
    };

    // `first` is the setup to begin with: the likely winner, since a short reply may not get past it.
    SpeedTuner(std::vector<CoreSetup> setups, Pace pace, size_t first = 0);

    // The setup for the next piece of work.
    const CoreSetup &current() const { return setups_[active_]; }

    // How long `tokens` tokens took with current(). May change what current() returns.
    void report(size_t tokens, double seconds);

    // While the phone is hot, only setups with at most this many threads are used. 0 lifts the limit.
    void limit_threads(int32_t limit);

    // Tokens per second of each setup, 0 while it is not measured. In the order of setups().
    std::vector<double> speeds() const;
    const std::vector<CoreSetup> &setups() const { return setups_; }

private:
    struct Record {
        double seconds_per_token = 0.0;
        bool measured = false;
    };

    bool allowed(size_t i) const { return limit_ == 0 || setups_[i].threads <= limit_ || i == fewest_; }
    size_t best() const;
    void start(size_t i);

    std::vector<CoreSetup> setups_;
    std::vector<Record> records_;
    Pace pace_;
    int32_t limit_ = 0;
    size_t fewest_ = 0;
    size_t active_ = 0;
    size_t next_check_ = 0;    // round robin over the setups that are not the best
    size_t since_check_ = 0;
    bool settling_ = true;  // the very first piece also reads the model's pages, so it never counts
    size_t trial_tokens_ = 0;
    double trial_seconds_ = 0.0;
};

} // namespace elvyn
