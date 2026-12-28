#include "elvyn_meaning.h"

#include <algorithm>
#include <cmath>

#include "common.h"

namespace elvyn {

bool MeaningModel::load(const std::string &path, int32_t threads) {
    ctx_.reset();
    llama_model_params model_params = llama_model_default_params();
    // Straight from the file, so Android can take the memory back at any time.
    model_params.use_extra_bufts = false;
    model_.reset(llama_model_load_from_file(path.c_str(), model_params));
    if (!model_) return false;
    llama_context_params params = llama_context_default_params();
    params.n_ctx = static_cast<uint32_t>(std::clamp(llama_model_n_ctx_train(model_.get()), 1, 512));
    params.n_batch = params.n_ctx; // such a model must see the whole text at once
    params.n_ubatch = params.n_ctx;
    params.n_threads = threads;
    params.n_threads_batch = threads;
    params.embeddings = true;
    ctx_.reset(llama_init_from_model(model_.get(), params));
    const auto pooling = ctx_ ? llama_pooling_type(ctx_.get()) : LLAMA_POOLING_TYPE_NONE;
    if (pooling == LLAMA_POOLING_TYPE_NONE || pooling == LLAMA_POOLING_TYPE_RANK) { // not a model of this kind
        ctx_.reset();
        model_.reset();
        return false;
    }
    return true;
}

std::vector<int8_t> MeaningModel::of(const std::string &text) {
    if (!ctx_) return {};
    const llama_vocab *vocab = llama_model_get_vocab(model_.get());
    // As text only: nothing that someone wrote may act as a mark of the model.
    std::vector<llama_token> tokens = common_tokenize(vocab, text, /*add_special=*/true, /*parse_special=*/false);
    const size_t most = llama_n_ctx(ctx_.get());
    if (tokens.size() > most) { // keeps the mark that ends every text
        tokens[most - 1] = tokens.back();
        tokens.resize(most);
    }
    if (tokens.empty()) return {};
    common_batch batch(ctx_.get());
    for (size_t i = 0; i < tokens.size(); ++i) batch.add(tokens[i], static_cast<llama_pos>(i), 0, true);
    if (llama_memory_t memory = llama_get_memory(ctx_.get())) llama_memory_clear(memory, true);
    if (llama_process(ctx_.get(), LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) return {};
    const float *row = llama_get_embeddings_seq(ctx_.get(), 0);
    if (row == nullptr) return {};
    const auto size = static_cast<size_t>(llama_model_n_embd_out(model_.get()));
    float largest = 0.0f;
    for (size_t i = 0; i < size; ++i) largest = std::max(largest, std::fabs(row[i]));
    if (!(largest > 0.0f) || !std::isfinite(largest)) return {};
    std::vector<int8_t> out(size);
    for (size_t i = 0; i < size; ++i) out[i] = static_cast<int8_t>(std::lround(row[i] / largest * 127.0f));
    return out;
}

} // namespace elvyn
