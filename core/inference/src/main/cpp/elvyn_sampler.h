#pragma once

#include <cstdint>
#include <vector>

#include "llama-cpp.h"

// Picks the next token. The same choice as llama.cpp's own chain (repeat penalty, top-k, top-p, min-p, temperature) with
// the same seed, but without a table look-up for every word the model knows: there are up to 250,000 of them, and only
// the last 64 tokens can carry a penalty.
// Free of JNI and Android calls: tested on the host in core/inference/src/test/cpp.
namespace elvyn {

struct SamplerSettings {
    float temperature = 0.6f;
    float top_p = 0.9f;
    float min_p = 0.05f;
    int32_t top_k = 40; // 0 or less: all
    float repeat_penalty = 1.1f;
    uint32_t seed = LLAMA_DEFAULT_SEED;
};

class Sampler {
public:
    Sampler(const llama_vocab *vocab, const SamplerSettings &settings);

    // The next token after the last one that `ctx` has read. Changes the logits in the context.
    llama_token next(llama_context *ctx) { return next(llama_get_logits_ith(ctx, -1)); }
    llama_token next(float *logits);

private:
    static constexpr size_t kRemembered = 64;

    void keep_best(const float *logits, size_t k);

    int32_t n_vocab_;
    size_t top_k_;
    bool sorted_; // the order decides which token a random number stands for, so it follows llama.cpp too
    float repeat_penalty_;
    std::vector<llama_token> never_; // tokens the model must not write
    std::vector<llama_token> recent_; // the last kRemembered tokens, in a ring
    size_t oldest_ = 0;
    std::vector<llama_token_data> candidates_;
    llama_sampler_ptr rest_;
};

} // namespace elvyn
