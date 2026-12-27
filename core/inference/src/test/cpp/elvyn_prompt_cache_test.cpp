// A new message must not make the model read the whole chat again, and reusing earlier work must not change the answer.
// Uses tiny models with random weights: a plain one, and a hybrid one built like Qwen3.5, whose recurrent layers
// cannot drop the end of what they have read.
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <functional>
#include <random>
#include <string>
#include <vector>

#include "common.h"
#include "elvyn_prompt_cache.h"
#include "gguf.h"
#include "llama-cpp.h"

namespace {

constexpr int kVocab = 128;
using Tokens = std::vector<llama_token>;

int failures = 0;

void check(bool ok, const std::string &name, const std::string &detail = "") {
    std::printf("%s: %s%s%s\n", ok ? "PASS" : "FAIL", name.c_str(), detail.empty() ? "" : " | ", detail.c_str());
    if (!ok) ++failures;
}

void fill_random(ggml_tensor *tensor, void *) {
    std::mt19937 rng(static_cast<unsigned>(std::hash<std::string>{}(tensor->name)));
    std::normal_distribution<float> normal(0.0f, 0.1f);
    std::vector<float> data(static_cast<size_t>(ggml_nelements(tensor)));
    for (float &v : data) v = normal(rng);
    ggml_backend_tensor_set(tensor, data.data(), 0, ggml_nbytes(tensor));
}

llama_model_ptr tiny_model(const std::string &arch) {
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

// Lets a decode run for `work_before_stop` graph steps, then stops it the way the app's Stop button does.
int work_before_stop = -1;

bool stop_now(void *) { return work_before_stop >= 0 && work_before_stop-- == 0; }

llama_context_ptr new_context(llama_model *model) {
    llama_context_params params = llama_context_default_params();
    params.n_ctx = 1024;
    params.n_batch = 64;
    params.n_ubatch = 32;
    params.n_threads = 2;
    params.n_threads_batch = 2;
    params.abort_callback = stop_now;
    return llama_context_ptr(llama_init_from_model(model, params));
}

bool decode(llama_context *ctx, const Tokens &tokens, size_t from, size_t to) {
    common_batch batch(ctx);
    for (size_t i = from; i < to; ++i) batch.add(tokens[i], static_cast<llama_pos>(i), 0, i + 1 == to);
    return llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get()) == 0;
}

// What the app does with a prompt: reuse, then read the rest and stop at every save point.
struct Chat {
    llama_context_ptr ctx;
    elvyn::PromptCache cache;
    size_t reused = 0;

    std::vector<float> read(const Tokens &prompt, size_t question_start) {
        reused = cache.reuse(ctx.get(), prompt);
        for (size_t i = reused; i < prompt.size();) {
            size_t stop = std::min(prompt.size(), i + 64);
            const auto points = elvyn::PromptCache::save_points(ctx.get(), prompt.size(), question_start);
            for (size_t p : points) {
                if (p > i) stop = std::min(stop, p);
            }
            if (!decode(ctx.get(), prompt, i, stop)) return {};
            if (std::find(points.begin(), points.end(), stop) != points.end()) cache.save(ctx.get(), stop);
            i = stop;
        }
        cache.set_tokens(prompt);
        const float *logits = llama_get_logits_ith(ctx.get(), -1);
        return std::vector<float>(logits, logits + kVocab);
    }

    void reply(const Tokens &prompt, const Tokens &answer) {
        Tokens all = prompt;
        all.insert(all.end(), answer.begin(), answer.end());
        for (size_t i = prompt.size(); i < all.size(); ++i) decode(ctx.get(), all, i, i + 1);
        cache.set_tokens(all);
    }
};

bool same(const std::vector<float> &a, const std::vector<float> &b) {
    if (a.size() != b.size() || a.empty()) return false;
    double error = 0, size = 0;
    for (size_t i = 0; i < a.size(); ++i) {
        error += (a[i] - b[i]) * (a[i] - b[i]);
        size += b[i] * b[i];
    }
    return size > 0 && error / size < 1e-4;
}

Tokens random_tokens(size_t n, unsigned seed) {
    std::mt19937 rng(seed);
    Tokens out(n);
    for (auto &t : out) t = static_cast<llama_token>(rng() % kVocab);
    return out;
}

void append(Tokens &to, const Tokens &from) { to.insert(to.end(), from.begin(), from.end()); }

void test_model(const std::string &arch, bool hybrid) {
    const llama_model_ptr model = tiny_model(arch);
    if (!model) {
        check(false, arch + ": tiny model");
        return;
    }
    check(llama_model_is_hybrid(model.get()) == hybrid, arch + ": is " + (hybrid ? "hybrid" : "plain"));

    const auto fresh = [&](const Tokens &prompt) {
        Chat chat{new_context(model.get()), {}, 0};
        return chat.read(prompt, 0);
    };

    // Eight turns. Each prompt is the whole history, a question, and a 6-token reply opening that history does not
    // keep, as with Qwen3.5's empty thinking block.
    Chat chat{new_context(model.get()), {}, 0};
    Tokens history = random_tokens(40, 1);
    const Tokens opening = random_tokens(6, 2);
    size_t most_read = 0;
    bool right = true;
    Tokens prompt;
    for (unsigned turn = 0; turn < 8; ++turn) {
        const Tokens question = random_tokens(20, 100 + turn), answer = random_tokens(30, 200 + turn);
        prompt = history;
        append(prompt, question);
        append(prompt, opening);
        right = right && same(chat.read(prompt, history.size()), fresh(prompt));
        if (turn > 0) most_read = std::max(most_read, prompt.size() - chat.reused);
        chat.reply(prompt, answer);
        append(history, question);
        append(history, answer);
    }
    check(right, arch + ": same answer as reading everything");
    // The last answer (30), the new question and opening (26), and the 16 tokens before the snapshot.
    check(most_read <= 30 + 26 + 16, arch + ": reads only the newest turn", "at most " + std::to_string(most_read) + " tokens of up to " + std::to_string(prompt.size()));

    // Reading ahead: the whole chat with the last answer in it, up to where the next message will begin. The message
    // itself then only costs its own words, and answering it is no different.
    chat.read(history, history.size());
    const size_t early = history.size() - chat.reused;

    // Regenerating right after that asks for the last prompt again.
    right = same(chat.read(prompt, prompt.size() - 26), fresh(prompt));
    check(right && prompt.size() - chat.reused <= 16, arch + ": regenerate", "read " + std::to_string(prompt.size() - chat.reused));

    chat.read(history, history.size());
    Tokens followed = history;
    append(followed, random_tokens(20, 500));
    append(followed, opening);
    right = same(chat.read(followed, history.size()), fresh(followed));
    check(right && followed.size() - chat.reused == 26, arch + ": read ahead",
          "read " + std::to_string(early) + " early, then " + std::to_string(followed.size() - chat.reused));
    chat.read(prompt, prompt.size() - 26);

    // The question itself can change, for example when it carried a retrieved memory that history leaves out.
    Tokens changed(prompt.begin(), prompt.end() - 26);
    append(changed, random_tokens(50, 7));
    right = same(chat.read(changed, prompt.size() - 26), fresh(changed));
    check(right && changed.size() - chat.reused <= 50, arch + ": changed question", "read " + std::to_string(changed.size() - chat.reused));

    // A pinned memory was forgotten, so tokens are missing from the beginning. What the model read of them must not count.
    Tokens forgotten(changed.begin(), changed.begin() + 20);
    forgotten.insert(forgotten.end(), changed.begin() + 32, changed.end());
    right = same(chat.read(forgotten, forgotten.size() - 50), fresh(forgotten));
    check(right && chat.reused <= 20 + 1, arch + ": forgotten memory leaves the cache", "kept " + std::to_string(chat.reused));

    // Stop while the reply is written. Whatever half of a token was done must not reach the next answer.
    Tokens stopped_prompt = changed;
    size_t stops = 0;
    right = true;
    most_read = 0;
    for (int work : {0, 2, 7, 13, 25}) {
        chat.read(stopped_prompt, stopped_prompt.size() - 20);
        Tokens all = stopped_prompt;
        append(all, random_tokens(10, 300 + static_cast<unsigned>(work)));
        size_t done = stopped_prompt.size();
        for (; done < all.size(); ++done) {
            if (done == stopped_prompt.size() + 5) work_before_stop = work;
            if (!decode(chat.ctx.get(), all, done, done + 1)) break;
        }
        stops += done < all.size() ? 1 : 0;
        work_before_stop = -1;
        chat.cache.set_interrupted({all.begin(), all.begin() + static_cast<std::ptrdiff_t>(done)});
        Tokens next(all.begin(), all.begin() + static_cast<std::ptrdiff_t>(done));
        append(next, random_tokens(20, 400));
        right = right && same(chat.read(next, done), fresh(next));
        most_read = std::max(most_read, next.size() - chat.reused);
    }
    check(right && stops >= 4, arch + ": stop while writing", std::to_string(stops) + " stops, then read at most " + std::to_string(most_read) + " tokens");
    check(most_read <= 10 + 20 + 16, arch + ": a stopped reply does not make it read the chat again");

    // Stop while a long message is read.
    Tokens longer = changed;
    append(longer, random_tokens(64, 11));
    stops = 0;
    right = true;
    for (int work : {0, 2, 7, 13, 25}) {
        chat.read(changed, changed.size() - 20);
        const size_t from = chat.cache.reuse(chat.ctx.get(), longer);
        work_before_stop = work;
        stops += decode(chat.ctx.get(), longer, from, std::min(longer.size(), from + 64)) ? 0 : 1;
        work_before_stop = -1;
        chat.cache.set_interrupted({longer.begin(), longer.begin() + static_cast<std::ptrdiff_t>(from)});
        right = right && same(chat.read(longer, changed.size()), fresh(longer));
        right = right && longer.size() - chat.reused <= 64 + 16;
    }
    check(right && stops >= 4, arch + ": stop while reading", std::to_string(stops) + " stops");

    // Another chat shares nothing, and nothing of the old one may leak into it.
    const Tokens other = random_tokens(90, 9);
    right = same(chat.read(other, 50), fresh(other));
    check(right && chat.reused < 8, arch + ": other chat starts over");

    chat.cache.clear(chat.ctx.get());
    right = same(chat.read(other, 50), fresh(other));
    check(right && chat.reused == 0 && (chat.cache.snapshot_bytes() > 0) == hybrid, arch + ": cleared cache");
}

} // namespace

int main() {
    llama_backend_init();
    llama_log_set([](ggml_log_level level, const char *text, void *) {
        if (level >= GGML_LOG_LEVEL_ERROR && level != GGML_LOG_LEVEL_CONT) std::fputs(text, stderr);
    }, nullptr);
    test_model("llama", false);
    test_model("qwen35", true);
    std::printf("%d failure(s)\n", failures);
    return failures == 0 ? 0 : 1;
}
