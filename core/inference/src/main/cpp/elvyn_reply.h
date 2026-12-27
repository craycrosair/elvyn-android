#pragma once

#include <atomic>
#include <cstdint>
#include <string>

// JNI-free pieces of reply generation, so scripts/native_host_tests.sh can test them.
namespace elvyn {

/**
 * Remembers which replies the user stopped.
 *
 * Every reply has a number, handed out before it starts. A Stop covers all numbers handed out so far, so it also
 * reaches a reply that is still waiting for its turn, and never the one that is asked for afterwards.
 */
class StopSignal {
public:
    void begin(int64_t reply) { active_.store(reply); }

    void stop_through(int64_t reply) {
        int64_t seen = stopped_through_.load();
        while (seen < reply && !stopped_through_.compare_exchange_weak(seen, reply)) {
        }
    }

    bool stopped() const { return stopped_through_.load(std::memory_order_relaxed) >= active_.load(std::memory_order_relaxed); }

private:
    std::atomic<int64_t> active_{INT64_MAX};
    std::atomic<int64_t> stopped_through_{0};
};

/**
 * Turns token bytes into whole characters. A character can be split over several tokens, so an unfinished one is held
 * back. Bytes that can never become a character turn into U+FFFD instead of holding back everything after them.
 */
class Utf8Stream {
public:
    std::string push(const std::string &bytes) {
        pending_ += bytes;
        std::string out;
        size_t i = 0;
        while (i < pending_.size()) {
            const size_t left = pending_.size() - i;
            const size_t need = sequence_length(byte(i));
            size_t good = need == 0 ? 0 : 1;
            while (good > 0 && good < need && good < left && continues(i, good)) ++good;
            if (need > 0 && good == need) {
                out.append(pending_, i, need);
                i += need;
            } else if (need > 0 && good == left) {
                break; // Unfinished but still possible: wait for the next token.
            } else {
                out += kReplacement;
                i += good > 0 ? good : 1;
            }
        }
        pending_.erase(0, i);
        return out;
    }

    /** What is left when the reply ends: U+FFFD for a character that was cut off, otherwise nothing. */
    std::string finish() {
        const bool cut_off = !pending_.empty();
        pending_.clear();
        return cut_off ? kReplacement : "";
    }

private:
    static constexpr const char *kReplacement = "\xEF\xBF\xBD";

    unsigned char byte(size_t i) const { return static_cast<unsigned char>(pending_[i]); }

    static size_t sequence_length(unsigned char first) {
        if (first < 0x80) return 1;
        if (first >= 0xC2 && first <= 0xDF) return 2;
        if (first >= 0xE0 && first <= 0xEF) return 3;
        if (first >= 0xF0 && first <= 0xF4) return 4;
        return 0;
    }

    /** Whether byte [offset] of the sequence at [start] is allowed: no overlong forms, surrogates or values past U+10FFFF. */
    bool continues(size_t start, size_t offset) const {
        const unsigned char first = byte(start);
        const unsigned char c = byte(start + offset);
        if (offset == 1) {
            if (first == 0xE0) return c >= 0xA0 && c <= 0xBF;
            if (first == 0xED) return c >= 0x80 && c <= 0x9F;
            if (first == 0xF0) return c >= 0x90 && c <= 0xBF;
            if (first == 0xF4) return c >= 0x80 && c <= 0x8F;
        }
        return c >= 0x80 && c <= 0xBF;
    }

    std::string pending_;
};

} // namespace elvyn
