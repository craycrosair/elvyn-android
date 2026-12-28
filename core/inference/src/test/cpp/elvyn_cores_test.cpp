// Moving a reply between processor cores must not change it, and must leave the calling thread as it was.
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <fstream>
#include <set>
#include <string>
#include <vector>

#include <dirent.h>
#include <sched.h>
#include <unistd.h>

#include "common.h"
#include "elvyn_cores.h"
#include "llama-cpp.h"
#include "tiny_model.h"

namespace {

int failures = 0;

void check(bool ok, const std::string &name, const std::string &detail = "") {
    std::printf("%s: %s%s%s\n", ok ? "PASS" : "FAIL", name.c_str(), detail.empty() ? "" : " | ", detail.c_str());
    if (!ok) ++failures;
}

cpu_set_t my_cores() {
    cpu_set_t set;
    CPU_ZERO(&set);
    sched_getaffinity(0, sizeof(set), &set);
    return set;
}

int threads_alive() {
    int n = 0;
    DIR *dir = opendir("/proc/self/task");
    while (const dirent *entry = readdir(dir)) n += entry->d_name[0] != '.';
    closedir(dir);
    return n;
}

int stop_after = -1;
bool stop_now(void *) { return stop_after >= 0 && stop_after-- == 0; }

llama_context_ptr new_context(llama_model *model) {
    llama_context_params params = llama_context_default_params();
    params.n_ctx = 1024;
    params.n_batch = 128;
    params.n_ubatch = 64;
    params.abort_callback = stop_now;
    return llama_context_ptr(llama_init_from_model(model, params));
}

using Decode = std::function<int32_t(common_batch &)>;

// Reads 130 tokens, writes 60, and returns what the model says after each step.
std::vector<float> reply(llama_context *ctx, const Decode &decode) {
    std::vector<float> all;
    common_batch batch(ctx);
    int32_t pos = 0;
    const auto step = [&](int32_t count) {
        batch.clear();
        for (int32_t i = 0; i < count; ++i, ++pos) batch.add((pos * 37 + 11) % kVocab, pos, 0, i + 1 == count);
        if (decode(batch) != 0) return false;
        const float *logits = llama_get_logits_ith(ctx, -1);
        all.insert(all.end(), logits, logits + kVocab);
        return true;
    };
    bool ok = step(128) && step(2);
    for (int i = 0; ok && i < 60; ++i) ok = step(1);
    return ok ? all : std::vector<float>{};
}

float worst_difference(const std::vector<float> &a, const std::vector<float> &b) {
    if (a.empty() || a.size() != b.size()) return INFINITY;
    float worst = 0.0f;
    for (size_t i = 0; i < a.size(); ++i) worst = std::max(worst, std::fabs(a[i] - b[i]));
    return worst;
}

void test_model(const std::string &arch) {
    const llama_model_ptr model = tiny_model(arch);
    const cpu_set_t home = my_cores();
    const int cores = CPU_COUNT(&home);
    std::vector<int32_t> fast;
    for (int32_t i = 0; i < CPU_SETSIZE && fast.empty(); ++i) {
        if (CPU_ISSET(i, &home)) fast.push_back(i); // pretend that one core is the fast one
    }

    const llama_context_ptr plain = new_context(model.get());
    llama_set_n_threads(plain.get(), 2, 2);
    const auto expected = reply(plain.get(), [&](common_batch &b) { return llama_process(plain.get(), LLAMA_PROCESS_TYPE_DECODE, b.get()); });

    elvyn::CoreRunner runner;
    llama_context_ptr ctx = new_context(model.get());
    runner.attach(ctx.get(), {std::max(cores, 4), fast}, 4);
    std::set<std::string> seen;
    int most_threads = 0;
    std::vector<float> got;
    {
        const elvyn::CoreRunner::Session session(runner);
        got = reply(ctx.get(), [&](common_batch &b) {
            seen.insert(elvyn::setup_name(runner.writing_setup()));
            const int32_t rc = runner.process(b);
            most_threads = std::max(most_threads, threads_alive());
            return rc;
        });
    }
    check(worst_difference(got, expected) < 1e-4f, arch + ": the reply is the same on any cores", std::to_string(worst_difference(got, expected)));
    check(seen.size() == 3, arch + ": every setup had its turn", runner.describe());
    const cpu_set_t after = my_cores();
    check(CPU_EQUAL(&home, &after), arch + ": the calling thread may run where it could before");

    const int kept = threads_alive();
    {
        const elvyn::CoreRunner::Session session(runner);
        runner.set_heat(elvyn::kHeatSevere);
        llama_memory_clear(llama_get_memory(ctx.get()), false);
        bool few = true;
        got = reply(ctx.get(), [&](common_batch &b) {
            const int32_t rc = runner.process(b);
            few = few && runner.writing_setup().threads <= 2;
            return rc;
        });
        check(!got.empty() && few, arch + ": a hot phone writes on, with two threads at most");
        runner.set_heat(elvyn::kHeatNone);
    }
    check(threads_alive() == kept, arch + ": a second reply starts no new threads", std::to_string(kept));

    {
        const elvyn::CoreRunner::Session session(runner);
        llama_memory_clear(llama_get_memory(ctx.get()), false);
        stop_after = 100;
        const auto cut = reply(ctx.get(), [&](common_batch &b) { return runner.process(b); });
        stop_after = -1;
        check(cut.empty(), arch + ": a Stop ends the work");
        llama_memory_clear(llama_get_memory(ctx.get()), false);
        got = reply(ctx.get(), [&](common_batch &b) { return runner.process(b); });
        check(worst_difference(got, expected) < 1e-4f, arch + ": and the next reply is right");

        const auto speeds = runner.measure(96, 4);
        bool complete = speeds.size() == 5 && speeds.front().name == "before" && speeds.back().name == "before, again";
        for (const auto &m : speeds) complete = complete && m.read_per_second > 0 && m.write_per_second > 0;
        check(complete, arch + ": the speed check measures every setup and the old way");
        got = reply(ctx.get(), [&](common_batch &b) { return runner.process(b); });
        check(worst_difference(got, expected) < 1e-4f, arch + ": a reply after the speed check is right");
        stop_after = 100;
        check(runner.measure(96, 4).size() < 5, arch + ": the speed check can be stopped");
        stop_after = -1;
    }

    runner.detach();
    ctx.reset();
    usleep(20000);
    check(threads_alive() < kept, arch + ": the threads end with the model", std::to_string(threads_alive()));
}

} // namespace

int main() {
    llama_backend_init();
    test_model("llama");
    test_model("qwen35");
    std::printf("%s\n", failures ? "FAILED" : "ALL PASSED");
    return failures ? 1 : 0;
}
