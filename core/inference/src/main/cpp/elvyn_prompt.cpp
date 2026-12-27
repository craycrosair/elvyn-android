#include "elvyn_prompt.h"

#include <exception>
#include <sstream>

#include "common.h"

namespace elvyn {
namespace {

std::string format_messages_fallback(const std::vector<common_chat_msg> &messages) {
    std::ostringstream oss;
    for (const auto &m : messages) {
        oss << "<|im_start|>" << m.role << "\n" << m.content << "<|im_end|>\n";
    }
    oss << "<|im_start|>assistant\n";
    return oss.str();
}

void warn(std::vector<std::string> *warnings, const std::string &message) {
    if (warnings != nullptr) warnings->push_back(message);
}

} // namespace

common_chat_prompt render_prompt(
        const common_chat_templates *templates,
        const std::vector<common_chat_msg> &messages,
        bool enable_thinking,
        std::vector<std::string> *warnings) {
    if (templates == nullptr || !common_chat_templates_was_explicit(templates)) {
        return common_chat_prompt(format_messages_fallback(messages));
    }
    common_chat_templates_inputs inputs;
    inputs.messages = messages;
    inputs.add_generation_prompt = true;
    inputs.use_jinja = true;
    inputs.enable_thinking = enable_thinking;
    try {
        return common_chat_templates_apply(templates, inputs).prompt;
    } catch (const std::exception &e) {
        warn(warnings, std::string("Jinja chat template failed (") + e.what() + "); retrying non-Jinja template detection");
    }
    try {
        inputs.use_jinja = false;
        return common_chat_templates_apply(templates, inputs).prompt;
    } catch (const std::exception &e) {
        warn(warnings, std::string("Non-Jinja chat template failed (") + e.what() + "); using ChatML fallback");
    }
    return common_chat_prompt(format_messages_fallback(messages));
}

std::vector<llama_token> tokenize_prompt(const llama_vocab *vocab, const common_chat_prompt &prompt) {
    const std::string text = prompt.str();
    bool add_special = true;
    const llama_token bos_tok = llama_vocab_bos(vocab);
    if (bos_tok != LLAMA_TOKEN_NULL) {
        const std::string bos_piece = common_token_to_piece(vocab, bos_tok, true);
        if (!bos_piece.empty() && text.rfind(bos_piece, 0) == 0) {
            add_special = false;
        }
    }
    return common_tokenize(vocab, text, add_special, true);
}

} // namespace elvyn
