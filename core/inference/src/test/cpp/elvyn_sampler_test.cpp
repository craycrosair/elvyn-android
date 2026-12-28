// ELVYN's own way to pick a token must pick what llama.cpp's would, only sooner.
#include <algorithm>
#include <chrono>
#include <cstdio>
#include <functional>
#include <random>
#include <set>
#include <string>
#include <vector>

#include "common.h"
#include "elvyn_sampler.h"
#include "sampling.h"
#include "tiny_model.h"

namespace {

int failures = 0;

void check(bool ok, const std::string &name, const std::string &detail = "") {
    std::printf("%s: %s%s%s\n", ok ? "PASS" : "FAIL", name.c_str(), detail.empty() ? "" : " | ", detail.c_str());
    if (!ok) ++failures;
}

using Pick = std::function<llama_token(llama_context *)>;

// Writes 300 tokens with the model's own logits, made more different from each other than random weights make them.
std::vector<llama_token> write(llama_model *model, const Pick &pick) {
    llama_context_params params = llama_context_default_params();
    params.n_ctx = 512;
    params.n_threads = 1;
    const llama_context_ptr ctx(llama_init_from_model(model, params));
    common_batch batch(ctx.get());
    std::vector<llama_token> out = {7};
    for (int i = 0; i < 300; ++i) {
        batch.clear();
        batch.add(out.back(), i, 0, true);
        if (llama_process(ctx.get(), LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) return {};
        float *logits = llama_get_logits_ith(ctx.get(), -1);
        for (int t = 0; t < kVocab; ++t) logits[t] = logits[t] * 4.0f - 1.0f;
        out.push_back(pick(ctx.get()));
    }
    return out;
}

} // namespace

int main() {
    llama_backend_init();
    const llama_model_ptr model = tiny_model("llama");
    const llama_vocab *vocab = llama_model_get_vocab(model.get());
    for (const elvyn::SamplerSettings s : {
             elvyn::SamplerSettings{0.6f, 0.9f, 0.05f, 40, 1.1f, 1},
             elvyn::SamplerSettings{0.2f, 0.9f, 0.05f, 40, 1.1f, 2},
             elvyn::SamplerSettings{1.5f, 1.0f, 0.0f, 0, 1.3f, 3},
             elvyn::SamplerSettings{0.8f, 0.5f, 0.05f, 5, 1.0f, 4},
             elvyn::SamplerSettings{0.0f, 0.9f, 0.05f, 40, 1.1f, 5},
             elvyn::SamplerSettings{0.7f, 0.9f, 0.05f, 1000, 1.1f, 6},
         }) {
        common_params_sampling params;
        params.temp = s.temperature;
        params.top_p = s.top_p;
        params.min_p = s.min_p;
        params.top_k = s.top_k;
        params.penalty_repeat = s.repeat_penalty;
        params.seed = s.seed;
        common_sampler *reference = common_sampler_init(model.get(), params);
        const auto expected = write(model.get(), [&](llama_context *ctx) {
            const llama_token token = common_sampler_sample(reference, ctx, -1);
            common_sampler_accept(reference, token, true);
            return token;
        });
        common_sampler_free(reference);
        elvyn::Sampler sampler(vocab, s);
        const auto got = write(model.get(), [&](llama_context *ctx) { return sampler.next(ctx); });
        const std::set<llama_token> different(got.begin(), got.end());
        check(!got.empty() && got == expected, "picks what llama.cpp picks",
              "temperature " + std::to_string(s.temperature) + ", " + std::to_string(different.size()) + " different tokens");
    }

    // A real vocabulary, for the time it takes. Only printed: a test must not depend on how fast the computer is.
    constexpr int kWords = 250000;
    std::mt19937 rng(1);
    std::normal_distribution<float> normal(0.0f, 3.0f);
    std::vector<float> logits(kWords);
    for (float &l : logits) l = normal(rng);
    llama_sampler *chain = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(chain, llama_sampler_init_penalties(kWords, 64, 1.1f, 0.0f, 0.0f));
    llama_sampler_chain_add(chain, llama_sampler_init_top_k(40));
    llama_sampler_chain_add(chain, llama_sampler_init_dist(1));
    for (int i = 0; i < 64; ++i) llama_sampler_accept(chain, i * 17);
    std::vector<llama_token_data> all(kWords);
    auto start = std::chrono::steady_clock::now();
    for (int round = 0; round < 20; ++round) {
        for (int i = 0; i < kWords; ++i) all[i] = {i, logits[i], 0.0f};
        llama_token_data_array array = {all.data(), all.size(), -1, false};
        llama_sampler_apply(chain, &array);
    }
    const std::chrono::duration<double, std::milli> theirs = std::chrono::steady_clock::now() - start;
    llama_sampler_free(chain);
    start = std::chrono::steady_clock::now();
    volatile float worst = 0.0f;
    for (int round = 0; round < 20; ++round) {
        std::vector<float> heap(logits.begin(), logits.begin() + 40);
        std::make_heap(heap.begin(), heap.end(), std::greater<>());
        for (int i = 40; i < kWords; ++i) {
            if (!(logits[i] > heap.front())) continue;
            std::pop_heap(heap.begin(), heap.end(), std::greater<>());
            heap.back() = logits[i];
            std::push_heap(heap.begin(), heap.end(), std::greater<>());
        }
        worst = worst + heap.front();
    }
    const std::chrono::duration<double, std::milli> ours = std::chrono::steady_clock::now() - start;
    std::printf("250,000 words: llama.cpp %.2f ms a token, one pass over the scores %.2f ms (%.1f)\n", theirs.count() / 20, ours.count() / 20, static_cast<double>(worst));

    std::printf("%s\n", failures ? "FAILED" : "ALL PASSED");
    return failures ? 1 : 0;
}
