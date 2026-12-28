#pragma once

#include <cstddef>
#include <cstdint>
#include <vector>

#include "llama.h"

namespace elvyn {

// Knows which tokens sequence 0 of a context has read, so a new prompt only has to read what changed.
// Free of JNI and Android calls: tested on the host in core/inference/src/test/cpp.
//
// Most models can drop the end of what they have read. Models with recurrent layers, such as Qwen3.5, cannot, and
// used to read the whole chat again for every message. For those, snapshots of the recurrent state are taken while
// a prompt is read, and the newest one inside the shared beginning is put back.
class PromptCache {
public:
    // Brings the context back to the longest usable beginning of `prompt` and returns its length, which is always
    // smaller than the prompt because the last token has to be read again to get an answer.
    // `pos` holds the position of each token of the prompt; empty means that they are simply counted.
    size_t reuse(llama_context *ctx, const std::vector<llama_token> &prompt, const std::vector<llama_pos> &pos = {});

    // Positions at which the caller must stop reading `prompt` and call save(). Empty when the model needs none.
    // `question_start` is where the newest message begins: the next prompt can differ from there on. When the prompt
    // ends there, it is read ahead of a message that is not written yet, and its very end is the point to come back to.
    static std::vector<size_t> save_points(const llama_context *ctx, size_t prompt_size, size_t question_start);

    // Call when exactly the first `n_tokens` tokens of the prompt have been read.
    void save(llama_context *ctx, size_t n_tokens);

    // Call with everything the context has read once a reply has finished.
    void set_tokens(std::vector<llama_token> tokens) {
        tokens_ = std::move(tokens);
        interrupted_ = false;
    }

    // Call when the context was stopped while reading. `tokens` is what it had read completely before that, and `end`
    // the position of what comes next.
    void set_interrupted(std::vector<llama_token> tokens, llama_pos end) {
        tokens_ = std::move(tokens);
        interrupted_ = true;
        interrupted_at_ = end;
    }

    // After an interruption: takes back what may be half read, so that the rest can be packed.
    void settle(llama_context *ctx);

    // Forgets everything, in the context too when one is given.
    void clear(llama_context *ctx);

    size_t snapshot_bytes() const;

    // Everything that was read of a chat as bytes, so that it can be stored and put back into a context of the same
    // model later, even after other chats or a restart. The bytes hold the chat's text as tokens: encrypt them.
    // 0 when there is nothing whole to keep, or fewer than `least` tokens, which are quicker to read again.
    size_t packed_size(llama_context *ctx, size_t least) const;
    bool pack(llama_context *ctx, uint8_t *out, size_t size) const;

    // Replaces what the context holds. False, with an empty context, when the bytes do not fit it.
    bool unpack(llama_context *ctx, const uint8_t *data, size_t size);

private:
    struct Snapshot {
        size_t n_tokens;
        std::vector<uint8_t> state;
    };
    std::vector<llama_token> tokens_;
    bool interrupted_ = false; // the newest part of the context may be half written
    llama_pos interrupted_at_ = 0;
    std::vector<Snapshot> snapshots_; // oldest first, never more than kMaxSnapshots
};

} // namespace elvyn
