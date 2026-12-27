#pragma once

#include <functional>
#include <random>
#include <string>
#include <vector>

#include "gguf.h"
#include "llama-cpp.h"

// Tiny models with random weights: a plain one, and a hybrid one built like Qwen3.5.
constexpr int kVocab = 128;

inline void fill_random(ggml_tensor *tensor, void *) {
    std::mt19937 rng(static_cast<unsigned>(std::hash<std::string>{}(tensor->name)));
    std::normal_distribution<float> normal(0.0f, 0.1f);
    std::vector<float> data(static_cast<size_t>(ggml_nelements(tensor)));
    for (float &v : data) v = normal(rng);
    ggml_backend_tensor_set(tensor, data.data(), 0, ggml_nbytes(tensor));
}

inline llama_model_ptr tiny_model(const std::string &arch) {
    gguf_context *meta = gguf_init_empty();
    const auto u32 = [&](const std::string &key, uint32_t value) { gguf_set_val_u32(meta, (arch + "." + key).c_str(), value); };
    gguf_set_val_str(meta, "general.architecture", arch.c_str());
    gguf_set_val_str(meta, "tokenizer.ggml.model", "no_vocab");
    u32("vocab_size", kVocab);
    u32("context_length", 1024);
    u32("embedding_length", 256);
    u32("block_count", 4);
    u32("feed_forward_length", 384);
    u32("attention.head_count", 2);
    u32("attention.head_count_kv", 2);
    gguf_set_val_f32(meta, (arch + ".attention.layer_norm_rms_epsilon").c_str(), 1e-5f);
    if (arch == "qwen35") {
        const uint32_t sections[4] = {32, 32, 32, 32};
        gguf_set_arr_data(meta, "qwen35.rope.dimension_sections", GGUF_TYPE_UINT32, sections, 4);
        u32("full_attention_interval", 2);
        u32("ssm.conv_kernel", 4);
        u32("ssm.inner_size", 256);
        u32("ssm.state_size", 128);
        u32("ssm.time_step_rank", 2);
        u32("ssm.group_count", 2);
    }
    llama_model_ptr model(llama_model_init_from_user(meta, fill_random, nullptr, llama_model_default_params()));
    gguf_free(meta);
    return model;
}
