// A new message must not make the model read the whole chat again, and reusing earlier work must not change the answer.
// Uses tiny models with random weights: a plain one, and a hybrid one built like Qwen3.5, whose recurrent layers
// cannot drop the end of what they have read.
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <functional>
#include <memory>
#include <random>
#include <string>
#include <vector>

#include "common.h"
#include "elvyn_photos.h"
#include "elvyn_prompt_cache.h"
#include "llama-cpp.h"
#include "tiny_model.h"

namespace {

using Tokens = std::vector<llama_token>;

int failures = 0;

void check(bool ok, const std::string &name, const std::string &detail = "") {
    std::printf("%s: %s%s%s\n", ok ? "PASS" : "FAIL", name.c_str(), detail.empty() ? "" : " | ", detail.c_str());
    if (!ok) ++failures;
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
        chat.cache.set_interrupted({all.begin(), all.begin() + static_cast<std::ptrdiff_t>(done)}, static_cast<llama_pos>(done));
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
        chat.cache.set_interrupted({longer.begin(), longer.begin() + static_cast<std::ptrdiff_t>(from)}, static_cast<llama_pos>(from));
        right = right && same(chat.read(longer, changed.size()), fresh(longer));
        right = right && longer.size() - chat.reused <= 64 + 16;
    }
    check(right && stops >= 4, arch + ": stop while reading", std::to_string(stops) + " stops");

    // The chat is put away, another one is answered, and it comes back into a new context, as after a restart.
    chat.read(history, history.size());
    std::vector<uint8_t> kept(chat.cache.packed_size(chat.ctx.get(), 1));
    check(!kept.empty() && chat.cache.pack(chat.ctx.get(), kept.data(), kept.size()), arch + ": a chat can be put away", std::to_string(kept.size()) + " bytes");
    check(chat.cache.packed_size(chat.ctx.get(), history.size() + 1) == 0, arch + ": a short chat is not worth it");
    chat.read(random_tokens(70, 21), 40);
    check(chat.cache.unpack(chat.ctx.get(), kept.data(), kept.size()), arch + ": and comes back");
    right = same(chat.read(followed, history.size()), fresh(followed));
    check(right && followed.size() - chat.reused == 26, arch + ": a chat that came back is not read again", "read " + std::to_string(followed.size() - chat.reused));
    Chat restarted{new_context(model.get()), {}, 0};
    check(restarted.cache.unpack(restarted.ctx.get(), kept.data(), kept.size()), arch + ": also after a restart");
    right = same(restarted.read(followed, history.size()), fresh(followed));
    check(right && followed.size() - restarted.reused == 26, arch + ": with the same answer");

    // Another chat is opened while this one is being written or read ahead: it can still be put away.
    right = true;
    size_t kept_chats = 0;
    most_read = 0;
    for (int work : {0, 2, 7, 13, 25}) {
        chat.read(changed, changed.size() - 20);
        Tokens all = changed;
        append(all, random_tokens(10, 600 + static_cast<unsigned>(work)));
        size_t done = changed.size();
        for (; done < all.size(); ++done) {
            if (done == changed.size() + 5) work_before_stop = work;
            if (!decode(chat.ctx.get(), all, done, done + 1)) break;
        }
        work_before_stop = -1;
        chat.cache.set_interrupted({all.begin(), all.begin() + static_cast<std::ptrdiff_t>(done)}, static_cast<llama_pos>(done));
        chat.cache.settle(chat.ctx.get());
        std::vector<uint8_t> half(chat.cache.packed_size(chat.ctx.get(), 1));
        kept_chats += !half.empty() && chat.cache.pack(chat.ctx.get(), half.data(), half.size()) ? 1 : 0;
        chat.read(random_tokens(70, 22), 40);
        right = right && chat.cache.unpack(chat.ctx.get(), half.data(), half.size());
        Tokens next(all.begin(), all.begin() + static_cast<std::ptrdiff_t>(done));
        append(next, random_tokens(20, 601));
        right = right && same(chat.read(next, done), fresh(next));
        most_read = std::max(most_read, next.size() - chat.reused);
    }
    check(right && kept_chats == 5 && most_read <= 10 + 20 + 16, arch + ": a chat that was stopped can be put away",
          std::to_string(kept_chats) + " of 5, then read at most " + std::to_string(most_read) + " tokens");

    // Damaged or foreign bytes must leave an empty context that still answers.
    right = true;
    for (const size_t cut : {size_t{0}, size_t{7}, size_t{40}, kept.size() / 2, kept.size() - 1}) {
        right = right && !chat.cache.unpack(chat.ctx.get(), kept.data(), cut);
        right = right && same(chat.read(changed, 50), fresh(changed)) && chat.reused == 0;
    }
    std::vector<uint8_t> wrong = kept;
    wrong[4] ^= 0xff; // the number of tokens
    right = right && !chat.cache.unpack(chat.ctx.get(), wrong.data(), wrong.size());
    const llama_model_ptr foreign = tiny_model(hybrid ? "llama" : "qwen35");
    Chat stranger{new_context(foreign.get()), {}, 0};
    right = right && !stranger.cache.unpack(stranger.ctx.get(), kept.data(), kept.size());
    check(right, arch + ": damaged or foreign bytes change nothing");

    // Another chat shares nothing, and nothing of the old one may leak into it.
    const Tokens other = random_tokens(90, 9);
    right = same(chat.read(other, 50), fresh(other));
    check(right && chat.reused < 8, arch + ": other chat starts over");

    chat.cache.clear(chat.ctx.get());
    right = same(chat.read(other, 50), fresh(other));
    check(right && chat.reused == 0 && (chat.cache.snapshot_bytes() > 0) == hybrid, arch + ": cleared cache");
}

// A chat with a photo in its second message, read as the app does it. The photo must be read once, count its positions
// the way the model wants, and not change the answer when it was read earlier.
void test_photos(const std::string &arch) {
    const llama_model_ptr model = tiny_model(arch);
    if (!model) return check(false, arch + ": tiny model for photos");
    const auto rope = llama_model_rope_type(model.get());
    const bool grid = rope == LLAMA_ROPE_TYPE_MROPE || rope == LLAMA_ROPE_TYPE_IMROPE;
    const auto photo = [&](const std::string &id, unsigned seed) {
        auto p = std::make_shared<elvyn::Photo>();
        p->id = id;
        p->n_embd = llama_model_n_embd_inp(model.get());
        p->n_tokens = 12; // four columns, three rows
        p->n_pos = grid ? 4 : 12;
        std::mt19937 rng(seed);
        std::normal_distribution<float> normal(0.0f, 0.1f);
        p->rows.resize(static_cast<size_t>(p->n_tokens) * static_cast<size_t>(p->n_embd));
        for (float &v : p->rows) v = normal(rng);
        for (int i = 0; grid && i < 12; ++i) p->grid.insert(p->grid.end(), {0, i / 4, i % 4, 0});
        return std::shared_ptr<const elvyn::Photo>(p);
    };
    const auto text = [](elvyn::Prompt &to, const Tokens &tokens) {
        if (to.pos.empty()) to.pos.push_back(0);
        for (const llama_token t : tokens) {
            to.tokens.push_back(t);
            to.pos.push_back(to.pos.back() + 1);
        }
    };
    const auto add = [&](elvyn::Prompt &to, const std::shared_ptr<const elvyn::Photo> &p) {
        const size_t begin = to.tokens.size();
        const llama_pos at = to.pos.back();
        to.pos.pop_back();
        for (int32_t i = 0; i < p->n_tokens; ++i) {
            to.tokens.push_back(p->stand_in(i));
            to.pos.push_back(grid ? at : at + i);
        }
        to.pos.push_back(at + p->n_pos);
        to.photos.push_back({begin, to.tokens.size(), p});
    };
    struct Reader {
        llama_context_ptr ctx;
        elvyn::PromptCache cache;
        size_t reused = 0;
        std::vector<float> read(const elvyn::Prompt &prompt) {
            reused = cache.reuse(ctx.get(), prompt.tokens, prompt.pos);
            auto points = elvyn::PromptCache::save_points(ctx.get(), prompt.tokens.size(), prompt.question_start);
            for (size_t &point : points) {
                if (const auto *at = prompt.photo_at(point)) point = at->begin;
            }
            common_batch batch(ctx.get());
            for (size_t i = reused, n = 0; i < prompt.tokens.size(); i += n) {
                size_t stop = prompt.tokens.size();
                for (const size_t p : points) {
                    if (p > i) stop = std::min(stop, p);
                }
                n = std::min<size_t>(5, prompt.run_length(i, stop)); // so small that a photo needs several
                batch.clear();
                elvyn::add_to_batch(batch, prompt, i, n);
                if (llama_process(ctx.get(), LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) return {};
                if (std::find(points.begin(), points.end(), i + n) != points.end()) cache.save(ctx.get(), i + n);
            }
            cache.set_tokens(prompt.tokens);
            const float *logits = llama_get_logits_ith(ctx.get(), -1);
            return std::vector<float>(logits, logits + kVocab);
        }
    };
    const auto fresh = [&](const elvyn::Prompt &prompt) { return Reader{new_context(model.get()), {}, 0}.read(prompt); };

    Reader chat{new_context(model.get()), {}, 0};
    elvyn::Prompt first;
    text(first, random_tokens(30, 1));
    first.question_start = first.tokens.size();
    add(first, photo("a", 1));
    text(first, random_tokens(24, 2));
    const auto answer = chat.read(first);
    check(same(answer, fresh(first)), arch + ": answers about a photo");

    elvyn::Prompt other = first;
    other.photos[0].photo = photo("b", 2);
    for (int32_t i = 0; i < 12; ++i) other.tokens[first.photos[0].begin + static_cast<size_t>(i)] = other.photos[0].photo->stand_in(i);
    check(!same(fresh(other), answer), arch + ": the photo matters");

    elvyn::Prompt second = first;
    text(second, random_tokens(20, 3));
    second.question_start = second.tokens.size();
    text(second, random_tokens(24, 4));
    const bool right = same(chat.read(second), fresh(second));
    check(right && chat.reused >= first.photos[0].end, arch + ": the next message does not read the photo again",
          "kept " + std::to_string(chat.reused) + " of " + std::to_string(second.tokens.size()));

    check(same(chat.read(other), fresh(other)) && chat.reused <= first.photos[0].begin, arch + ": another photo leaves nothing of the first");
}

} // namespace

int main() {
    llama_backend_init();
    llama_log_set([](ggml_log_level level, const char *text, void *) {
        if (level >= GGML_LOG_LEVEL_ERROR && level != GGML_LOG_LEVEL_CONT) std::fputs(text, stderr);
    }, nullptr);
    test_model("llama", false);
    test_model("qwen35", true);
    test_photos("llama");
    test_photos("qwen35");
    std::printf("%d failure(s)\n", failures);
    return failures == 0 ? 0 : 1;
}
