#include "elvyn_prompt.h"

#include <exception>
#include <utility>

#include "common.h"

namespace elvyn {
namespace {

// Roles and contents are marked as input, as llama.cpp's Jinja engine does for the values it is given.
common_chat_prompt format_messages_fallback(const std::vector<common_chat_msg> &messages) {
    common_chat_prompt prompt;
    for (const auto &m : messages) {
        prompt.append("<|im_start|>");
        prompt.append(m.role, COMMON_CHAT_MARK_INPUT);
        prompt.append("\n");
        prompt.append(m.content, COMMON_CHAT_MARK_INPUT);
        prompt.append("<|im_end|>\n");
    }
    prompt.append("<|im_start|>assistant\n");
    return prompt;
}

// The non-Jinja engine returns plain text with no record of what came from a message. Render placeholders,
// then put each message back as marked input.
common_chat_prompt apply_non_jinja(const common_chat_templates *templates, common_chat_templates_inputs inputs) {
    inputs.use_jinja = false;
    std::vector<std::string> contents;
    for (auto &m : inputs.messages) {
        const std::string placeholder = "\x02" + std::to_string(contents.size()) + "\x03";
        contents.push_back(std::exchange(m.content, placeholder));
    }
    const std::string text = common_chat_templates_apply(templates, inputs).prompt.str();

    common_chat_prompt prompt;
    size_t start = 0;
    for (size_t i = 0; i < contents.size(); ++i) {
        const std::string &placeholder = inputs.messages[i].content;
        const size_t pos = text.find(placeholder, start);
        if (pos == std::string::npos) continue; // the template leaves this message out
        prompt.append(text.substr(start, pos - start));
        prompt.append(contents[i], COMMON_CHAT_MARK_INPUT);
        start = pos + placeholder.size();
    }
    prompt.append(text.substr(start));
    return prompt;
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
        return format_messages_fallback(messages);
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
        return apply_non_jinja(templates, inputs);
    } catch (const std::exception &e) {
        warn(warnings, std::string("Non-Jinja chat template failed (") + e.what() + "); using ChatML fallback");
    }
    return format_messages_fallback(messages);
}

std::vector<llama_token> tokenize_prompt(
        const llama_vocab *vocab, const common_chat_prompt &prompt, size_t *question_start) {
    // BOS and EOS go around the whole prompt, not around each part, unless the template already wrote BOS.
    bool add_special = true;
    const llama_token bos_tok = llama_vocab_bos(vocab);
    if (bos_tok != LLAMA_TOKEN_NULL && !prompt.parts.empty() && !prompt.parts.front().is_input()) {
        const std::string bos_piece = common_token_to_piece(vocab, bos_tok, true);
        if (!bos_piece.empty() && prompt.parts.front().text.rfind(bos_piece, 0) == 0) {
            add_special = false;
        }
    }

    std::vector<llama_token> tokens;
    if (add_special && llama_vocab_get_add_bos(vocab)) tokens.push_back(bos_tok);
    if (question_start != nullptr) *question_start = 0;
    for (const auto &part : prompt.parts) {
        // Roles and contents are both input, and a content follows its role, so the last one is the newest message.
        if (question_start != nullptr && part.is_input()) *question_start = tokens.size();
        const auto piece = common_tokenize(vocab, part.text, /* add_special */ false, /* parse_special */ !part.is_input());
        tokens.insert(tokens.end(), piece.begin(), piece.end());
    }
    if (add_special && llama_vocab_get_add_eos(vocab)) tokens.push_back(llama_vocab_eos(vocab));
    return tokens;
}

} // namespace elvyn
