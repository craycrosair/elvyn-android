#include "elvyn_cores.h"

#include <algorithm>
#include <chrono>
#include <cstdio>
#include <optional>
#include <utility>

#include <sched.h>

#include "ggml-backend.h"
#include "ggml-cpu.h"
#include "ggml.h"

namespace elvyn {
namespace {

using Clock = std::chrono::steady_clock;

constexpr SpeedTuner::Pace kWritingPace = {.trial = 6, .check_after = 256, .settle = true};
constexpr SpeedTuner::Pace kReadingPace = {.trial = 64, .check_after = 4096, .settle = false};
// Shorter pieces are read at another speed, so they say nothing about the cores.
constexpr int32_t kTellingRead = 64;
// While the phone is hot.
constexpr int32_t kHotThreads = 2;

template <typename Function>
Function *cpu_function(const char *name) {
    const ggml_backend_reg_t cpu = ggml_backend_reg_by_name("CPU");
    return cpu ? reinterpret_cast<Function *>(ggml_backend_reg_get_proc_address(cpu, name)) : nullptr;
}

double seconds_since(Clock::time_point start) { return std::chrono::duration<double>(Clock::now() - start).count(); }

} // namespace

std::string setup_name(const CoreSetup &setup) {
    return std::to_string(setup.threads) + (setup.fast_cores_only ? " fast" : " any");
}

// The threads of every setup that was used so far. They sleep unless their setup is at work.
struct CoreRunner::Pools {
    decltype(ggml_threadpool_new) *create = cpu_function<decltype(ggml_threadpool_new)>("ggml_threadpool_new");
    decltype(ggml_threadpool_free) *destroy = cpu_function<decltype(ggml_threadpool_free)>("ggml_threadpool_free");
    decltype(ggml_threadpool_pause) *pause = cpu_function<decltype(ggml_threadpool_pause)>("ggml_threadpool_pause");

    std::vector<std::pair<CoreSetup, ggml_threadpool *>> pools;
    std::optional<CoreSetup> active;
    cpu_set_t home{}; // where the calling thread may run outside a Session
    bool home_known = false;

    ~Pools() {
        for (const auto &[setup, pool] : pools) destroy(pool);
    }

    ggml_threadpool *get(const CoreSetup &setup, const CoreLayout &layout) {
        if (!create || !destroy || !pause) return nullptr;
        for (const auto &[known, pool] : pools) {
            if (known == setup) return pool;
        }
        ggml_threadpool_params params = ggml_threadpool_params_default(setup.threads);
        params.paused = true; // Also lets the calling thread move to its cores when the first work starts.
        if (setup.fast_cores_only) {
            for (const int32_t core : layout.fast) params.cpumask[core] = true;
        }
        ggml_threadpool *pool = create(&params);
        if (pool) pools.emplace_back(setup, pool);
        return pool;
    }

    void go_home() const {
        if (home_known) sched_setaffinity(0, sizeof(home), &home);
    }

    void sleep() {
        active.reset();
        for (const auto &[setup, pool] : pools) pause(pool);
    }
};

CoreRunner::CoreRunner() : writing_({{}}, kWritingPace), reading_({{}}, kReadingPace) {}
CoreRunner::~CoreRunner() = default;

void CoreRunner::attach(llama_context *ctx, const CoreLayout &layout, int32_t max_threads) {
    detach();
    ctx_ = ctx;
    layout_ = layout;
    std::erase_if(layout_.fast, [](int32_t core) { return core < 0 || core >= GGML_MAX_N_THREADS; });
    max_threads_ = std::clamp(max_threads, 1, std::max(1, layout.total));
    const auto setups = core_setups(layout_.total, static_cast<int32_t>(layout_.fast.size()), max_threads_);
    // Reading is mostly sums, which more cores share well. Writing mostly waits for memory, which they do not, so it
    // begins with four threads as ELVYN always did: a reply too short to try anything is no slower than before.
    const auto four = std::find_if(setups.begin(), setups.end(), [](const CoreSetup &s) { return s.threads >= 4; });
    writing_ = SpeedTuner(setups, kWritingPace, static_cast<size_t>(four - setups.begin()));
    reading_ = SpeedTuner(setups, kReadingPace, setups.size() - 1);
    pools_ = std::make_unique<Pools>();
}

void CoreRunner::detach() {
    if (ctx_) llama_detach_threadpool(ctx_);
    ctx_ = nullptr;
    pools_.reset();
}

CoreRunner::Session::Session(CoreRunner &runner) : runner_(runner) {
    if (Pools *pools = runner_.pools_.get()) pools->home_known = sched_getaffinity(0, sizeof(pools->home), &pools->home) == 0;
}

CoreRunner::Session::~Session() {
    if (Pools *pools = runner_.pools_.get()) {
        pools->sleep();
        pools->go_home();
    }
}

void CoreRunner::use(const CoreSetup &setup) {
    if (pools_->active == setup) return;
    pools_->go_home(); // New threads start where their maker is, so this comes before get().
    llama_set_n_threads(ctx_, setup.threads, setup.threads);
    ggml_threadpool *pool = pools_->get(setup, layout_);
    if (pool) {
        llama_attach_threadpool(ctx_, pool, pool);
    } else {
        llama_detach_threadpool(ctx_);
    }
    pools_->active = setup;
}

void CoreRunner::use_new_threads(int32_t threads) {
    pools_->sleep();
    pools_->go_home();
    llama_set_n_threads(ctx_, threads, threads);
    llama_detach_threadpool(ctx_);
}

int32_t CoreRunner::process(common_batch &batch) {
    const auto n_tokens = static_cast<int32_t>(batch.size());
    SpeedTuner &tuner = n_tokens > 1 ? reading_ : writing_;
    const int32_t limit = heat() >= kHeatSevere ? kHotThreads : 0;
    reading_.limit_threads(limit);
    writing_.limit_threads(limit);
    use(tuner.current());
    const auto start = Clock::now();
    const int32_t rc = llama_process(ctx_, LLAMA_PROCESS_TYPE_DECODE, batch.get());
    if (rc == 0 && (n_tokens == 1 || n_tokens >= kTellingRead)) {
        tuner.report(static_cast<size_t>(n_tokens), seconds_since(start));
    }
    return rc;
}

std::vector<CoreRunner::Measured> CoreRunner::measure(int32_t read_tokens, int32_t write_tokens) {
    const int32_t vocab = llama_vocab_n_tokens(llama_model_get_vocab(llama_get_model(ctx_)));
    llama_memory_t memory = llama_get_memory(ctx_);
    common_batch batch(ctx_);
    const auto run = [&](int32_t first, int32_t count) {
        batch.clear();
        for (int32_t i = first; i < first + count; ++i) {
            batch.add(static_cast<llama_token>((1009LL * i + 31) % vocab), i, 0, i + 1 == first + count);
        }
        return llama_process(ctx_, LLAMA_PROCESS_TYPE_DECODE, batch.get()) == 0;
    };
    const auto one = [&](Measured &out) {
        llama_memory_clear(memory, false);
        auto start = Clock::now();
        if (!run(0, read_tokens)) return false;
        out.read_per_second = read_tokens / seconds_since(start);
        if (!run(read_tokens, 1)) return false; // Wakes the threads up.
        start = Clock::now();
        for (int32_t i = 1; i <= write_tokens; ++i) {
            if (!run(read_tokens + i, 1)) return false;
        }
        out.write_per_second = write_tokens / seconds_since(start);
        return true;
    };

    std::vector<Measured> all;
    // First and last, so that a phone that slowed down meanwhile shows in the numbers.
    const auto before = [&](const char *name) {
        use_new_threads(std::min(4, max_threads_));
        all.push_back({name});
        return one(all.back());
    };
    bool ok = before("before");
    for (const CoreSetup &setup : writing_.setups()) {
        if (!ok) break;
        use(setup);
        all.push_back({setup_name(setup)});
        ok = one(all.back());
    }
    if (ok) ok = before("before, again");
    if (!ok) all.pop_back();
    llama_memory_clear(memory, false);
    return all;
}

std::string CoreRunner::describe() const {
    std::string out;
    const std::vector<double> read = reading_.speeds(), write = writing_.speeds();
    for (size_t i = 0; i < write.size(); ++i) {
        char line[96];
        std::snprintf(line, sizeof(line), "%s%s: read %.1f, write %.1f", i ? "; " : "",
                      setup_name(writing_.setups()[i]).c_str(), read[i], write[i]);
        out += line;
    }
    return out;
}

} // namespace elvyn
