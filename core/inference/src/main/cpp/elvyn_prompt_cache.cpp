#include "elvyn_prompt_cache.h"

#include <algorithm>
#include <cstring>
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

namespace {

struct PackedHead {
    uint32_t magic;
    uint32_t n_tokens;
    uint64_t snapshot_tokens; // of the newest snapshot, or 0
    uint64_t snapshot_bytes;
    uint64_t state_bytes;
};
constexpr uint32_t kPackedMagic = 0x31434c45; // "ELC1"

} // namespace

void PromptCache::settle(llama_context *ctx) {
    llama_memory_t mem = llama_get_memory(ctx);
    if (!interrupted_ || mem == nullptr || tokens_.empty()) return;
    if (!cannot_drop_the_end(ctx)) {
        if (llama_memory_seq_pos_max(mem, 0) >= interrupted_at_ - 1 && llama_memory_seq_rm(mem, 0, interrupted_at_, -1)) interrupted_ = false;
        return;
    }
    // Back to the newest snapshot. With a photo in the chat its position is not known here, and the chat is read again.
    const bool counted = static_cast<size_t>(interrupted_at_) == tokens_.size();
    if (!counted || snapshots_.empty() || snapshots_.back().n_tokens > tokens_.size()) return;
    const Snapshot &s = snapshots_.back();
    if (llama_state_seq_set_data_ext(ctx, s.state.data(), s.state.size(), 0, LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY) == s.state.size() &&
        llama_memory_seq_rm(mem, 0, static_cast<llama_pos>(s.n_tokens), -1)) {
        tokens_.resize(s.n_tokens);
        interrupted_ = false;
    } else {
        clear(ctx);
    }
}

size_t PromptCache::packed_size(llama_context *ctx, size_t least) const {
    if (interrupted_ || tokens_.empty() || tokens_.size() < least) return 0;
    const size_t state = llama_state_seq_get_size(ctx, 0);
    if (state == 0) return 0;
    return sizeof(PackedHead) + tokens_.size() * sizeof(llama_token) + (snapshots_.empty() ? 0 : snapshots_.back().state.size()) + state;
}

bool PromptCache::pack(llama_context *ctx, uint8_t *out, size_t size) const {
    const size_t before = sizeof(PackedHead) + tokens_.size() * sizeof(llama_token);
    const Snapshot *newest = snapshots_.empty() ? nullptr : &snapshots_.back();
    const size_t snapshot = newest ? newest->state.size() : 0;
    if (size <= before + snapshot) return false;
    PackedHead head{kPackedMagic, static_cast<uint32_t>(tokens_.size()), newest ? newest->n_tokens : 0, snapshot, size - before - snapshot};
    std::memcpy(out, &head, sizeof(head));
    std::memcpy(out + sizeof(head), tokens_.data(), tokens_.size() * sizeof(llama_token));
    if (newest) std::memcpy(out + before, newest->state.data(), snapshot);
    return llama_state_seq_get_data(ctx, out + before + snapshot, head.state_bytes, 0) == head.state_bytes;
}

bool PromptCache::unpack(llama_context *ctx, const uint8_t *data, size_t size) {
    clear(ctx);
    PackedHead head{};
    if (size < sizeof(head)) return false;
    std::memcpy(&head, data, sizeof(head));
    size_t left = size - sizeof(head);
    if (head.magic != kPackedMagic || head.n_tokens == 0 || head.n_tokens > left / sizeof(llama_token)) return false;
    left -= head.n_tokens * sizeof(llama_token);
    if (head.snapshot_bytes > left || head.state_bytes != left - head.snapshot_bytes || head.snapshot_tokens > head.n_tokens) return false;
    const uint8_t *at = data + sizeof(head);
    std::vector<llama_token> tokens(head.n_tokens);
    std::memcpy(tokens.data(), at, tokens.size() * sizeof(llama_token));
    at += tokens.size() * sizeof(llama_token);
    if (llama_state_seq_set_data(ctx, at + head.snapshot_bytes, head.state_bytes, 0) != head.state_bytes) {
        clear(ctx);
        return false;
    }
    tokens_ = std::move(tokens);
    if (head.snapshot_bytes > 0) snapshots_.push_back({head.snapshot_tokens, {at, at + head.snapshot_bytes}});
    return true;
}

size_t PromptCache::snapshot_bytes() const {
    size_t bytes = 0;
    for (const auto &s : snapshots_) bytes += s.state.size();
    return bytes;
}

} // namespace elvyn
