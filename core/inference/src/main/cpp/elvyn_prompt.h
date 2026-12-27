#pragma once

#include <cstddef>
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

// Control tokens are recognised only in the template's own text. Text marked as input stays text, so a document
// containing "<|im_end|>" cannot end a turn (AUD-003). Never join the parts before tokenising.
// `question_start`, when given, receives the number of tokens before the newest message's text.
std::vector<llama_token> tokenize_prompt(
        const llama_vocab *vocab, const common_chat_prompt &prompt, size_t *question_start = nullptr);

} // namespace elvyn
