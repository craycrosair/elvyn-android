#pragma once

#include <cstddef>
#include <memory>
#include <string>
#include <vector>

#include "chat.h"
#include "llama.h"

// Turns chat messages into prompt tokens. Free of JNI and Android calls so it can be tested on the host
// with a real vocabulary: see core/inference/src/test/cpp.
namespace elvyn {

// Renders messages with the model's own chat template, or ChatML when it has none or the template fails.
// Template failures are described in `warnings` when given. Every role and message is marked as input in the result.
common_chat_prompt render_prompt(
        const common_chat_templates *templates,
        const std::vector<common_chat_msg> &messages,
        bool enable_thinking,
        std::vector<std::string> *warnings = nullptr);

// Whether the template itself opened the model's thinking, as Qwen3.5's does. The reply then begins inside it, without
// the tag that says so.
bool opens_thinking(const common_chat_prompt &prompt);

// When the last message is the assistant's own, the reply goes on where that text ends. Takes the message out and returns
// its text, or nothing. Add it to the prompt with add_text, behind kCloseThinking when the template opens the thinking.
std::string take_begun_reply(std::vector<common_chat_msg> &messages);

// What ends the thinking that the template opened, so that the text of an answer can follow.
inline constexpr const char *kCloseThinking = "\n</think>\n\n";

struct Photo;

struct PhotoSpan {
    size_t begin;
    size_t end;
    std::shared_ptr<const Photo> photo;
};

struct Prompt {
    std::vector<llama_token> tokens; // below -1 inside a photo, see Photo::stand_in
    std::vector<llama_pos> pos;      // the position of each token, and at the end the position of what comes next
    std::vector<PhotoSpan> photos;
    size_t question_start = 0;       // the number of tokens before the newest message's text

    const PhotoSpan *photo_at(size_t index) const;
    // How many tokens from `from` on, but not beyond `end`, can go into one batch: a photo and text never share one.
    size_t run_length(size_t from, size_t end) const;
    void cut(size_t size); // keeps the first `size` tokens; must not cut a photo
    void add_text(const llama_vocab *vocab, const std::string &text); // at the end, never read as control tokens
};

// A photo and the text that stands for it in a message until the prompt is tokenised.
struct PhotoMark {
    std::string mark;
    std::shared_ptr<const Photo> photo;
};

// A text that nobody can have written into a message or a document: it is random and new for every prompt.
std::string new_photo_mark();

// Control tokens are recognised only in the template's own text. Text marked as input stays text, so a document
// containing "<|im_end|>" cannot end a turn (AUD-003), nor can one bring a photo with it. Never join the parts before
// tokenising.
Prompt tokenize_prompt(const llama_vocab *vocab, const common_chat_prompt &prompt, const std::vector<PhotoMark> &photos = {});

} // namespace elvyn
