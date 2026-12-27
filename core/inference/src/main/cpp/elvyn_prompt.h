#pragma once

#include <string>
#include <vector>

#include "chat.h"
#include "llama.h"

// Turns chat messages into prompt tokens. Free of JNI and Android calls so it can be tested on the host
// with a real vocabulary: see core/inference/src/test/cpp.
namespace elvyn {

// Renders messages with the model's own chat template, or ChatML when it has none or the template fails.
// Template failures are described in `warnings` when given.
common_chat_prompt render_prompt(
        const common_chat_templates *templates,
        const std::vector<common_chat_msg> &messages,
        bool enable_thinking,
        std::vector<std::string> *warnings = nullptr);

std::vector<llama_token> tokenize_prompt(const llama_vocab *vocab, const common_chat_prompt &prompt);

} // namespace elvyn
