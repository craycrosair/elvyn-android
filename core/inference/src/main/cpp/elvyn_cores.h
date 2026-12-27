#pragma once

#include <atomic>
#include <cstdint>
#include <memory>
#include <string>
#include <vector>

#include "common.h"
#include "elvyn_speed_tuner.h"
#include "llama.h"

// Runs the model on the processor cores that make it fastest, with threads that stay alive between tokens. Left alone,
// ggml starts new threads for every token and lets them run on any core.
// Free of JNI and Android calls: tested on the host in core/inference/src/test/cpp.
namespace elvyn {

struct CoreLayout {
    int32_t total = 1;
    std::vector<int32_t> fast; // numbers of the fastest cores; empty when all are alike or it is unknown
};

// How warm the phone says it is, as in Android's PowerManager.
enum Heat : int32_t { kHeatNone = 0, kHeatModerate = 2, kHeatSevere = 3, kHeatCritical = 4 };

class CoreRunner {
public:
    CoreRunner();
    ~CoreRunner();
    CoreRunner(const CoreRunner &) = delete;
    CoreRunner &operator=(const CoreRunner &) = delete;

    // Call after every new context. `max_threads` is the most threads that may work at once.
    void attach(llama_context *ctx, const CoreLayout &layout, int32_t max_threads);
    // Call before the context is freed.
    void detach();

    // Lasts for one reply. The calling thread works too, so it moves between cores; afterwards it is as before, and
    // the other threads sleep.
    class Session {
    public:
        explicit Session(CoreRunner &runner);
        ~Session();
        Session(const Session &) = delete;
        Session &operator=(const Session &) = delete;

    private:
        CoreRunner &runner_;
    };

    // llama_process with the best cores for this batch. Only inside a Session.
    int32_t process(common_batch &batch);

    // Any thread may call this at any time.
    void set_heat(int32_t heat) { heat_.store(heat, std::memory_order_relaxed); }
    int32_t heat() const { return heat_.load(std::memory_order_relaxed); }

    // Measures every setup with made-up text, and the way ELVYN worked before (new threads for every token).
    // Forgets what the context has read. Stops early when llama_process fails, for example after a Stop.
    struct Measured {
        std::string name;
        double read_per_second = 0.0;
        double write_per_second = 0.0;
    };
    std::vector<Measured> measure(int32_t read_tokens, int32_t write_tokens);

    // The setup that writes at the moment, for the diagnostics.
    CoreSetup writing_setup() const { return writing_.current(); }
    std::string describe() const;

private:
    struct Pools;

    void use(const CoreSetup &setup);
    void use_new_threads(int32_t threads);

    llama_context *ctx_ = nullptr;
    CoreLayout layout_;
    int32_t max_threads_ = 1;
    SpeedTuner writing_;
    SpeedTuner reading_;
    std::unique_ptr<Pools> pools_;
    std::atomic<int32_t> heat_{kHeatNone};
};

std::string setup_name(const CoreSetup &setup);

} // namespace elvyn
