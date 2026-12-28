#include "elvyn_prompt.h"

#include <algorithm>
#include <exception>
#include <random>
#include <string_view>
#include <utility>

#include "common.h"
#include "elvyn_photos.h"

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

bool opens_thinking(const common_chat_prompt &prompt) {
    if (prompt.parts.empty() || prompt.parts.back().is_input()) return false;
    const std::string &end = prompt.parts.back().text;
    const size_t last = end.find_last_not_of(" \n");
    return last != std::string::npos && std::string_view(end).substr(0, last + 1).ends_with("<think>");
}

std::string take_begun_reply(std::vector<common_chat_msg> &messages) {
    if (messages.size() < 2 || messages.back().role != "assistant") return {};
    std::string text = std::move(messages.back().content);
    messages.pop_back();
    return text;
}

const PhotoSpan *Prompt::photo_at(size_t index) const {
    for (const auto &span : photos) {
        if (index >= span.begin && index < span.end) return &span;
    }
    return nullptr;
}

size_t Prompt::run_length(size_t from, size_t end) const {
    for (const auto &span : photos) {
        if (from < span.begin) return std::min(end, span.begin) - from;
        if (from < span.end) return std::min(end, span.end) - from;
    }
    return end - from;
}

void Prompt::cut(size_t size) {
    if (size >= tokens.size()) return;
    tokens.resize(size);
    pos.resize(size + 1);
    while (!photos.empty() && photos.back().begin >= size) photos.pop_back();
}

void Prompt::add_text(const llama_vocab *vocab, const std::string &text) {
    for (const llama_token token : common_tokenize(vocab, text, /* add_special */ false, /* parse_special */ false)) {
        tokens.push_back(token);
        pos.push_back(pos.back() + 1);
    }
}

std::string new_photo_mark() {
    std::random_device random;
    std::string mark = "<photo ";
    for (int i = 0; i < 4; ++i) mark += std::to_string(random()) + (i < 3 ? "-" : ">");
    return mark;
}

Prompt tokenize_prompt(const llama_vocab *vocab, const common_chat_prompt &prompt, const std::vector<PhotoMark> &photos) {
    // BOS and EOS go around the whole prompt, not around each part, unless the template already wrote BOS.
    bool add_special = true;
    const llama_token bos_tok = llama_vocab_bos(vocab);
    if (bos_tok != LLAMA_TOKEN_NULL && !prompt.parts.empty() && !prompt.parts.front().is_input()) {
        const std::string bos_piece = common_token_to_piece(vocab, bos_tok, true);
        if (!bos_piece.empty() && prompt.parts.front().text.rfind(bos_piece, 0) == 0) {
            add_special = false;
        }
    }

    Prompt out;
    llama_pos next = 0;
    const auto add = [&](const std::vector<llama_token> &tokens) {
        for (const llama_token token : tokens) {
            out.tokens.push_back(token);
            out.pos.push_back(next++);
        }
    };
    const auto add_text = [&](const std::string &text, bool parse_special) {
        if (!text.empty()) add(common_tokenize(vocab, text, /* add_special */ false, parse_special));
    };
    const auto add_photo = [&](const std::shared_ptr<const Photo> &photo) {
        add(photo->before);
        const size_t begin = out.tokens.size();
        for (int32_t i = 0; i < photo->n_tokens; ++i) {
            out.tokens.push_back(photo->stand_in(i));
            out.pos.push_back(photo->grid.empty() ? next + i : next);
        }
        next += photo->n_pos;
        out.photos.push_back({begin, out.tokens.size(), photo});
        add(photo->after);
    };

    if (add_special && llama_vocab_get_add_bos(vocab)) add({bos_tok});
    for (const auto &part : prompt.parts) {
        // Roles and contents are both input, and a content follows its role, so the last one is the newest message.
        if (part.is_input()) out.question_start = out.tokens.size();
        size_t from = 0;
        while (part.is_input()) {
            size_t at = std::string::npos;
            const PhotoMark *found = nullptr;
            for (const auto &p : photos) {
                const size_t here = part.text.find(p.mark, from);
                if (here < at) {
                    at = here;
                    found = &p;
                }
            }
            if (found == nullptr) break;
            add_text(part.text.substr(from, at - from), false);
            add_photo(found->photo);
            from = at + found->mark.size();
        }
        add_text(part.text.substr(from), !part.is_input());
    }
    if (add_special && llama_vocab_get_add_eos(vocab)) add({llama_vocab_eos(vocab)});
    out.pos.push_back(next);
    return out;
}

} // namespace elvyn
