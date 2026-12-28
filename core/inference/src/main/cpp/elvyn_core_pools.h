#pragma once

#include <cstdint>
#include <optional>
#include <utility>
#include <vector>

#include <sched.h>

#include "elvyn_speed_tuner.h"
#include "ggml-backend.h"
#include "ggml-cpu.h"
#include "ggml.h"

namespace elvyn {

struct CoreLayout {
    int32_t total = 1;
    std::vector<int32_t> fast; // numbers of the fastest cores; empty when all are alike or it is unknown
};

// A function of ggml's processor code, which can be in either library (elvyn_cpu.h). Null when it has none of that name.
template <typename Function>
Function *cpu_function(const char *name) {
    const ggml_backend_reg_t cpu = ggml_backend_reg_by_name("CPU");
    return cpu ? reinterpret_cast<Function *>(ggml_backend_reg_get_proc_address(cpu, name)) : nullptr;
}

// The threads of every setup that was used so far. They sleep unless their setup is at work.
struct CorePools {
    decltype(ggml_threadpool_new) *create = cpu_function<decltype(ggml_threadpool_new)>("ggml_threadpool_new");
    decltype(ggml_threadpool_free) *destroy = cpu_function<decltype(ggml_threadpool_free)>("ggml_threadpool_free");
    decltype(ggml_threadpool_pause) *pause = cpu_function<decltype(ggml_threadpool_pause)>("ggml_threadpool_pause");

    std::vector<std::pair<CoreSetup, ggml_threadpool *>> pools;
    std::optional<CoreSetup> active;
    cpu_set_t home{}; // where the calling thread may run outside a Session
    bool home_known = false;

    CorePools() = default;
    CorePools(const CorePools &) = delete;
    CorePools &operator=(const CorePools &) = delete;
    ~CorePools() {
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

    void remember_home() { home_known = sched_getaffinity(0, sizeof(home), &home) == 0; }

    void go_home() const {
        if (home_known) sched_setaffinity(0, sizeof(home), &home);
    }

    void sleep() {
        active.reset();
        for (const auto &[setup, pool] : pools) pause(pool);
    }
};

} // namespace elvyn
