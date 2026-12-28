#include "elvyn_prompt_cache.h"

#include <algorithm>
#include <utility>

namespace elvyn {
namespace {

// One before the newest message and one near the end of the prompt.
constexpr size_t kMaxSnapshots = 2;

// The next prompt repeats this one except for the opening of the reply, which can differ (Qwen3.5 writes an empty
// thinking block there and drops it from past turns). That opening is shorter than this many tokens.
constexpr size_t kReplyOpening = 16;

bool cannot_drop_the_end(const llama_context *ctx) {
    const llama_model *model = llama_get_model(ctx);
    return llama_model_is_recurrent(model) || llama_model_is_hybrid(model);
}

} // namespace

size_t PromptCache::reuse(llama_context *ctx, const std::vector<llama_token> &prompt, const std::vector<llama_pos> &pos) {
    // Equal beginnings have equal positions, so those of the new prompt serve for what was read, too.
    const auto pos_of = [&](size_t index) { return pos.empty() ? static_cast<llama_pos>(index) : pos[index]; };
    llama_memory_t mem = llama_get_memory(ctx);
    if (mem == nullptr || tokens_.empty() || prompt.empty()) {
        clear(ctx);
        return 0;
    }
    const size_t limit = std::min(tokens_.size(), prompt.size() - 1);
    const size_t common = static_cast<size_t>(
            std::mismatch(tokens_.begin(), tokens_.begin() + static_cast<std::ptrdiff_t>(limit), prompt.begin()).first -
            tokens_.begin());
    snapshots_.erase(std::remove_if(snapshots_.begin(), snapshots_.end(),
                                    [&](const Snapshot &s) { return s.n_tokens > common; }),
                     snapshots_.end());

    const bool interrupted = std::exchange(interrupted_, false);

    // Everything read so far is still wanted, so nothing has to be dropped.
    if (!interrupted && common == tokens_.size() && llama_memory_seq_pos_max(mem, 0) == pos_of(common) - 1) {
        return common;
    }
    if (common > 0 && !cannot_drop_the_end(ctx) && llama_memory_seq_pos_min(mem, 0) == 0 &&
        llama_memory_seq_pos_max(mem, 0) >= pos_of(common) - 1 &&
        llama_memory_seq_rm(mem, 0, pos_of(common), -1)) {
        return common;
    }
    if (!snapshots_.empty()) {
        const Snapshot &s = snapshots_.back();
        const size_t restored = llama_state_seq_set_data_ext(
                ctx, s.state.data(), s.state.size(), 0, LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY);
        if (restored == s.state.size() && llama_memory_seq_rm(mem, 0, pos_of(s.n_tokens), -1)) {
            return s.n_tokens;
        }
    }
    clear(ctx);
    return 0;
}

std::vector<size_t> PromptCache::save_points(const llama_context *ctx, size_t prompt_size, size_t question_start) {
    std::vector<size_t> points;
    if (!cannot_drop_the_end(ctx)) return points;
    if (question_start > 0 && question_start == prompt_size) return {prompt_size};
    const size_t end = prompt_size > kReplyOpening ? prompt_size - kReplyOpening : 0;
    if (question_start > 0 && question_start < end) points.push_back(question_start);
    if (end > 0) points.push_back(end);
    return points;
}

void PromptCache::save(llama_context *ctx, size_t n_tokens) {
    if (!snapshots_.empty() && snapshots_.back().n_tokens >= n_tokens) return; // still valid: reuse() dropped the others
    Snapshot s{n_tokens, {}};
    s.state.resize(llama_state_seq_get_size_ext(ctx, 0, LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY));
    if (s.state.empty() || llama_state_seq_get_data_ext(ctx, s.state.data(), s.state.size(), 0,
                                                        LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY) != s.state.size()) {
        return; // without a snapshot the next prompt is read in full, as before
    }
    if (snapshots_.size() == kMaxSnapshots) snapshots_.erase(snapshots_.begin());
    snapshots_.push_back(std::move(s));
}

void PromptCache::clear(llama_context *ctx) {
    tokens_.clear();
    interrupted_ = false;
    snapshots_.clear();
    if (ctx == nullptr) return;
    if (llama_memory_t mem = llama_get_memory(ctx)) llama_memory_clear(mem, false);
}

size_t PromptCache::snapshot_bytes() const {
    size_t bytes = 0;
    for (const auto &s : snapshots_) bytes += s.state.size();
    return bytes;
}

} // namespace elvyn
