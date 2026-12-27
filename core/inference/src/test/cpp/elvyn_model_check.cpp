// Loads a real GGUF file with the pinned llama.cpp and answers one question through the app's own prompt code.
// Run with scripts/check_mode_models.sh. It proves a file loads and answers on a computer, not how it runs on a phone.
#include <algorithm>
#include <cstdio>
#include <string>
#include <vector>

#include "common.h"
#include "elvyn_prompt.h"
#include "sampling.h"

namespace {

int fail(const std::string &why) {
    std::fprintf(stderr, "FAIL: %s\n", why.c_str());
    return 1;
}

bool decode(llama_context *ctx, const std::vector<llama_token> &tokens, llama_pos start) {
    constexpr size_t kBatch = 128;
    common_batch batch(ctx);
    for (size_t i = 0; i < tokens.size(); i += kBatch) {
        batch.clear();
        for (size_t j = i; j < std::min(tokens.size(), i + kBatch); ++j) {
            batch.add(tokens[j], start + static_cast<llama_pos>(j), 0, j + 1 == tokens.size());
        }
        if (llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) return false;
    }
    return true;
}

} // namespace

int main(int argc, char **argv) {
    if (argc != 2) return fail("usage: elvyn_model_check MODEL.gguf");
    llama_backend_init();
    llama_model *model = llama_model_load_from_file(argv[1], llama_model_default_params());
    if (model == nullptr) return fail("the model does not load");

    // The app's Balanced profile: 4096 tokens of context and a Q8_0 cache.
    llama_context_params params = llama_context_default_params();
    params.n_ctx = 4096;
    params.n_batch = 256;
    params.n_ubatch = 128;
    params.type_k = GGML_TYPE_Q8_0;
    params.type_v = GGML_TYPE_Q8_0;
    params.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_ENABLED;
    llama_context *ctx = llama_init_from_model(model, params);
    if (ctx == nullptr) return fail("no context with the Balanced profile");

    const common_chat_templates_ptr templates = common_chat_templates_init(model, "");
    if (!templates || !common_chat_templates_was_explicit(templates.get())) return fail("the file has no chat template");

    common_chat_msg question;
    question.role = "user";
    question.content = "What does the Linux command ls do? Answer in one short sentence.";
    std::vector<std::string> warnings;
    const auto prompt = elvyn::render_prompt(templates.get(), {question}, /*enable_thinking=*/false, &warnings);
    for (const auto &w : warnings) std::printf("warning: %s\n", w.c_str());
    if (!warnings.empty()) return fail("the app would not use this model's own template");

    const llama_vocab *vocab = llama_model_get_vocab(model);
    const std::vector<llama_token> tokens = elvyn::tokenize_prompt(vocab, prompt);
    if (!decode(ctx, tokens, 0)) return fail("the prompt does not decode");

    common_params_sampling sampling;
    sampling.temp = 0.0f;
    common_sampler *sampler = common_sampler_init(model, sampling);
    std::string answer;
    bool ended = false;
    for (int i = 0; i < 96; ++i) {
        const llama_token token = common_sampler_sample(sampler, ctx, -1);
        common_sampler_accept(sampler, token, true);
        if (llama_vocab_is_eog(vocab, token)) {
            ended = true;
            break;
        }
        answer += common_token_to_piece(ctx, token);
        if (!decode(ctx, {token}, static_cast<llama_pos>(tokens.size() + i))) return fail("a reply token does not decode");
    }
    std::printf("answer: %s\n", answer.c_str());
    if (answer.find("<think>") != std::string::npos) return fail("the model thinks although thinking is off");
    if (answer.find("list") == std::string::npos && answer.find("List") == std::string::npos) return fail("the answer makes no sense");
    if (!ended) return fail("the reply never ended");
    std::printf("PASS\n");
    return 0;
}
