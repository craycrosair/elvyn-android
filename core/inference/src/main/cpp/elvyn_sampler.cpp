#include "elvyn_sampler.h"

#include <algorithm>
#include <cmath>
#include <stdexcept>

namespace elvyn {
namespace {

bool better(const llama_token_data &a, const llama_token_data &b) { return a.logit > b.logit; }

} // namespace

Sampler::Sampler(const llama_vocab *vocab, const SamplerSettings &settings)
    : n_vocab_(llama_vocab_n_tokens(vocab)),
      top_k_(settings.top_k > 0 ? std::min<size_t>(settings.top_k, n_vocab_) : n_vocab_),
      sorted_(settings.top_k > 0),
      repeat_penalty_(settings.repeat_penalty),
      rest_(llama_sampler_chain_init(llama_sampler_chain_default_params())) {
    if (!rest_) throw std::runtime_error("no sampler");
    int32_t n_never = 0;
    const llama_token *never = llama_vocab_get_suppress_tokens(vocab, &n_never);
    never_.assign(never, never + n_never);
    recent_.reserve(kRemembered);
    candidates_.reserve(top_k_);
    llama_sampler_chain_add(rest_.get(), llama_sampler_init_top_p(settings.top_p, 0));
    llama_sampler_chain_add(rest_.get(), llama_sampler_init_min_p(settings.min_p, 0));
    llama_sampler_chain_add(rest_.get(), llama_sampler_init_temp(settings.temperature));
    llama_sampler_chain_add(rest_.get(), settings.temperature == 0.0f ? llama_sampler_init_greedy() : llama_sampler_init_dist(settings.seed));
}

void Sampler::keep_best(const float *logits, size_t k) {
    candidates_.clear();
    for (size_t i = 0; i < k; ++i) candidates_.push_back({static_cast<llama_token>(i), logits[i], 0.0f});
    if (k == static_cast<size_t>(n_vocab_)) return;
    // A heap with the worst of the best on top. Nearly every token fails the comparison with it.
    std::make_heap(candidates_.begin(), candidates_.end(), better);
    float worst = candidates_.front().logit;
    for (int32_t i = static_cast<int32_t>(k); i < n_vocab_; ++i) {
        if (!(logits[i] > worst)) continue;
        std::pop_heap(candidates_.begin(), candidates_.end(), better);
        candidates_.back() = {i, logits[i], 0.0f};
        std::push_heap(candidates_.begin(), candidates_.end(), better);
        worst = candidates_.front().logit;
    }
}

llama_token Sampler::next(float *logits) {
    for (const llama_token token : never_) logits[token] = -INFINITY;
    if (repeat_penalty_ != 1.0f) {
        for (size_t i = 0; i < recent_.size(); ++i) {
            const llama_token token = recent_[i];
            // Once for each token, however often it was written.
            if (std::find(recent_.begin(), recent_.begin() + static_cast<std::ptrdiff_t>(i), token) != recent_.begin() + static_cast<std::ptrdiff_t>(i)) continue;
            float &logit = logits[token];
            logit = logit <= 0.0f ? logit * repeat_penalty_ : logit / repeat_penalty_;
        }
    }
    keep_best(logits, top_k_);
    if (sorted_) std::sort(candidates_.begin(), candidates_.end(), better);

    llama_token_data_array array = {candidates_.data(), candidates_.size(), -1, sorted_};
    llama_sampler_apply(rest_.get(), &array);
    const llama_token token = array.data[array.selected].id;

    if (recent_.size() < kRemembered) {
        recent_.push_back(token);
    } else {
        recent_[oldest_] = token;
        oldest_ = (oldest_ + 1) % kRemembered;
    }
    return token;
}

} // namespace elvyn
