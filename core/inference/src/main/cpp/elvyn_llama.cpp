#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <exception>
#include <mutex>
#include <new>
#include <sstream>
#include <string>
#include <unistd.h>
#include <vector>

#ifndef ELVYN_ANDROID_ABI
#define ELVYN_ANDROID_ABI "unknown"
#endif

#include "chat.h"
#include "common.h"
#include "elvyn_cores.h"
#include "elvyn_cpu.h"
#include "elvyn_meaning.h"
#include "elvyn_photos.h"
#include "elvyn_picture_files.h"
#include "elvyn_pictures.h"
#include "elvyn_prompt.h"
#include "elvyn_prompt_cache.h"
#include "elvyn_reply.h"
#include "elvyn_sampler.h"
#include "elvyn_voice.h"
#include "gguf.h"
#include "llama.h"

#define LOG_TAG "ElvynLlama"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO,  LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN,  LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

// Status codes mapped to Kotlin ElvynError
constexpr jint STATUS_OK               = 0;
constexpr jint STATUS_NOT_LOADED       = 1;
constexpr jint STATUS_LOAD_FAILED      = 2;
constexpr jint STATUS_CONTEXT_FAILED   = 3;
constexpr jint STATUS_CONTEXT_OVERFLOW = 4;
constexpr jint STATUS_CANCELLED        = 5;
constexpr jint STATUS_DECODE_FAILED    = 6;
constexpr jint STATUS_INVALID_ARG      = 7;
constexpr jint STATUS_MAX_TOKENS       = 8;
constexpr jint STATUS_CONTEXT_LIMIT    = 9;
// 10 was used for malformed output, which no longer fails a reply.
constexpr jint STATUS_TIMEOUT          = 11;
constexpr jint STATUS_TOO_HOT          = 12;
constexpr jint STATUS_PHOTO_MISSING    = 13;

constexpr int kOverflowHeadroom = 8;
constexpr int32_t kDecodeAborted = 2; // llama_process: the abort callback stopped it

struct CpuTopology {
    int32_t total_cores = 1;
    int32_t perf_cores = 0;
    int32_t eff_cores = 0;
    std::vector<int32_t> perf_core_numbers;
    int64_t max_freq_khz = 0;
    int64_t min_freq_khz = 0;
    int32_t recommended_threads = 2;
};

CpuTopology detect_cpu_topology() {
    CpuTopology topo;
    long online = sysconf(_SC_NPROCESSORS_ONLN);
    topo.total_cores = (online > 0) ? static_cast<int32_t>(online) : 1;

    std::vector<int64_t> max_freqs;
    std::vector<int32_t> cores; // whose frequency is max_freqs[i]
    for (int cpu = 0; cpu < std::min(topo.total_cores, 32); ++cpu) {
        char path[128];
        std::snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", cpu);
        FILE *fp = std::fopen(path, "r");
        if (!fp) continue;
        long long freq = 0;
        if (std::fscanf(fp, "%lld", &freq) == 1 && freq > 0) {
            max_freqs.push_back(static_cast<int64_t>(freq));
            cores.push_back(cpu);
        }
        std::fclose(fp);
    }

    if (!max_freqs.empty()) {
        const auto [mn, mx] = std::minmax_element(max_freqs.begin(), max_freqs.end());
        topo.min_freq_khz = *mn;
        topo.max_freq_khz = *mx;
        if (*mx > *mn) {
            const int64_t threshold = (*mx * 85) / 100;
            for (size_t i = 0; i < max_freqs.size(); ++i) {
                if (max_freqs[i] >= threshold) topo.perf_core_numbers.push_back(cores[i]);
                else topo.eff_cores++;
            }
            topo.perf_cores = static_cast<int32_t>(topo.perf_core_numbers.size());
        }
    }

    if (topo.perf_cores >= 2) {
        topo.recommended_threads = std::min(topo.perf_cores, 6);
    } else if (topo.total_cores > 2) {
        topo.recommended_threads = std::max(2, std::min(4, topo.total_cores - 1));
    } else {
        topo.recommended_threads = std::max(1, topo.total_cores);
    }
    return topo;
}

struct ElvynNativeState {
    std::mutex mutex;
    std::atomic<bool> backend_initialized{false};
    elvyn::StopSignal stop_signal;
    std::atomic<bool> model_loaded{false}; // Readable during a reply, which holds the mutex.

    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    common_chat_templates_ptr chat_templates;
    elvyn::CoreRunner cores;
    int32_t n_ctx = 0;
    int32_t n_threads = 4;
    int32_t active_batch = 256;
    int32_t active_ubatch = 128;
    bool active_use_mmap = true;
    bool active_flash_attn = false;
    std::string active_kv_type = "F16";
    std::string loaded_path;

    // What llama_memory sequence 0 has read. Cleared on model unload, decode error, cancel or failed reuse.
    elvyn::PromptCache prompt_cache;

    // The photos of the chat as the loaded model reads them. They mean nothing to another model.
    elvyn::PhotoShelf photos;

    // Reusable UTF-16 conversion scratch buffer (protected by mutex) to avoid per-token alloc churn.
    std::vector<jchar> utf16_scratch;

    // Metrics from the most recent load / generation (measured directly, never estimated)
    int64_t last_load_ms = 0;
    int32_t last_prompt_tokens = 0;
    int32_t last_prefix_reused_tokens = 0;
    int32_t last_decode_tokens = 0;
    int32_t last_requested_budget = 0;
    int32_t last_effective_budget = 0;
    int32_t last_available_context = 0;
    int64_t last_prompt_eval_ms = 0;
    int64_t last_ttft_ms = 0;
    int64_t last_decode_ms = 0;

    std::mutex error_mutex;
    std::string last_error;

    void set_last_error(const std::string &msg) {
        std::lock_guard<std::mutex> lock(error_mutex);
        last_error = msg;
    }

    std::string get_last_error() {
        std::lock_guard<std::mutex> lock(error_mutex);
        return last_error;
    }

    void clear_last_error() {
        std::lock_guard<std::mutex> lock(error_mutex);
        last_error.clear();
    }

    void clear_kv_cache_locked() {
        prompt_cache.clear(ctx);
    }

    void release_context_locked() {
        prompt_cache.clear(nullptr);
        cores.detach();
        if (ctx != nullptr) {
            llama_free(ctx);
            ctx = nullptr;
        }
        n_ctx = 0;
        active_flash_attn = false;
        active_kv_type = "F16";
    }

    void release_model_locked() {
        model_loaded.store(false);
        release_context_locked();
        photos.clear();
        chat_templates.reset();
        if (model != nullptr) {
            llama_model_free(model);
            model = nullptr;
        }
        loaded_path.clear();
        last_load_ms = 0;
        last_prompt_tokens = 0;
        last_prefix_reused_tokens = 0;
        last_decode_tokens = 0;
        last_prompt_eval_ms = 0;
        last_ttft_ms = 0;
        last_decode_ms = 0;
    }
};

ElvynNativeState &state() {
    static ElvynNativeState s;
    return s;
}

void elvyn_llama_log_callback(ggml_log_level level, const char *text, void *) {
    if (!text) return;
    // Never log prompts or user content; llama.cpp logs metadata/warnings.
    int prio = ANDROID_LOG_DEBUG;
    if (level == GGML_LOG_LEVEL_ERROR) prio = ANDROID_LOG_ERROR;
    else if (level == GGML_LOG_LEVEL_WARN) prio = ANDROID_LOG_WARN;
    else if (level == GGML_LOG_LEVEL_INFO) prio = ANDROID_LOG_INFO;
    else return;
    __android_log_print(prio, LOG_TAG, "%s", text);
}

bool abort_callback(void *data) {
    const auto *signal = static_cast<const elvyn::StopSignal *>(data);
    return signal && signal->stopped();
}

int64_t read_rss_mb_from_proc(const char *field_name) {
    FILE *fp = std::fopen("/proc/self/status", "r");
    if (!fp) return 0;
    char line[256];
    int64_t kb = 0;
    const size_t len = std::strlen(field_name);
    while (std::fgets(line, sizeof(line), fp)) {
        if (std::strncmp(line, field_name, len) == 0) {
            long long val = 0;
            if (std::sscanf(line + len, "%lld", &val) == 1) {
                kb = static_cast<int64_t>(val);
            }
            break;
        }
    }
    std::fclose(fp);
    return kb / 1024;
}

/**
 * Converts standard UTF-8 (including 4-byte emojis / supplementary planes) into a Java UTF-16 jstring
 * using env->NewString(). Avoids CheckJNI aborts caused by env->NewStringUTF().
 */
jstring utf8_to_jstring_with_buf(JNIEnv *env, const std::string &utf8, std::vector<jchar> &out) {
    out.clear();
    if (out.capacity() < utf8.size()) {
        out.reserve(utf8.size());
    }
    const auto *b = reinterpret_cast<const unsigned char *>(utf8.data());
    const size_t n = utf8.size();
    size_t i = 0;
    while (i < n) {
        uint32_t cp = 0xFFFD;
        unsigned char c = b[i];
        if ((c & 0x80) == 0x00) {
            cp = c;
            i += 1;
        } else if ((c & 0xE0) == 0xC0 && i + 1 < n && (b[i + 1] & 0xC0) == 0x80) {
            cp = ((c & 0x1F) << 6) | (b[i + 1] & 0x3F);
            i += 2;
        } else if ((c & 0xF0) == 0xE0 && i + 2 < n && (b[i + 1] & 0xC0) == 0x80 && (b[i + 2] & 0xC0) == 0x80) {
            cp = ((c & 0x0F) << 12) | ((b[i + 1] & 0x3F) << 6) | (b[i + 2] & 0x3F);
            i += 3;
        } else if ((c & 0xF8) == 0xF0 && i + 3 < n && (b[i + 1] & 0xC0) == 0x80 && (b[i + 2] & 0xC0) == 0x80 && (b[i + 3] & 0xC0) == 0x80) {
            cp = ((c & 0x07) << 18) | ((b[i + 1] & 0x3F) << 12) | ((b[i + 2] & 0x3F) << 6) | (b[i + 3] & 0x3F);
            i += 4;
        } else {
            i += 1;
        }
        if (cp <= 0xFFFF) {
            out.push_back(static_cast<jchar>(cp));
        } else if (cp <= 0x10FFFF) {
            cp -= 0x10000;
            out.push_back(static_cast<jchar>(0xD800 | (cp >> 10)));
            out.push_back(static_cast<jchar>(0xDC00 | (cp & 0x3FF)));
        } else {
            out.push_back(static_cast<jchar>(0xFFFD));
        }
    }
    return env->NewString(out.data(), static_cast<jsize>(out.size()));
}

jstring utf8_to_jstring_safe(JNIEnv *env, const std::string &utf8) {
    std::vector<jchar> out;
    return utf8_to_jstring_with_buf(env, utf8, out);
}

std::string jstring_to_utf8_safe(JNIEnv *env, jstring jstr) {
    if (!jstr) return "";
    const jsize len = env->GetStringLength(jstr);
    if (len <= 0) return "";
    const jchar *chars = env->GetStringChars(jstr, nullptr);
    if (!chars) return "";

    std::string out;
    out.reserve(static_cast<size_t>(len));
    for (jsize i = 0; i < len; ++i) {
        uint32_t cp = chars[i];
        if (cp >= 0xD800 && cp <= 0xDBFF && i + 1 < len) {
            const uint32_t low = chars[i + 1];
            if (low >= 0xDC00 && low <= 0xDFFF) {
                cp = 0x10000 + (((cp - 0xD800) << 10) | (low - 0xDC00));
                ++i;
            } else {
                cp = 0xFFFD;
            }
        } else if (cp >= 0xDC00 && cp <= 0xDFFF) {
            cp = 0xFFFD;
        }
        if (cp <= 0x7F) {
            out.push_back(static_cast<char>(cp));
        } else if (cp <= 0x7FF) {
            out.push_back(static_cast<char>(0xC0 | (cp >> 6)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else if (cp <= 0xFFFF) {
            out.push_back(static_cast<char>(0xE0 | (cp >> 12)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        } else {
            out.push_back(static_cast<char>(0xF0 | (cp >> 18)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 12) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3F)));
            out.push_back(static_cast<char>(0x80 | (cp & 0x3F)));
        }
    }
    env->ReleaseStringChars(jstr, chars);
    return out;
}

std::string json_escape(const std::string &s) {
    std::ostringstream out;
    for (unsigned char c : s) {
        switch (c) {
            case '"':  out << "\\\""; break;
            case '\\': out << "\\\\"; break;
            case '\b': out << "\\b"; break;
            case '\f': out << "\\f"; break;
            case '\n': out << "\\n"; break;
            case '\r': out << "\\r"; break;
            case '\t': out << "\\t"; break;
            default:
                if (c < 0x20) {
                    char buf[8];
                    std::snprintf(buf, sizeof(buf), "\\u%04x", c);
                    out << buf;
                } else {
                    out << static_cast<char>(c);
                }
        }
    }
    return out.str();
}

struct GgufContextGuard {
    struct gguf_context *ctx = nullptr;
    ~GgufContextGuard() {
        if (ctx != nullptr) {
            gguf_free(ctx);
        }
    }
};

struct JniLocalRefGuard {
    JNIEnv *env = nullptr;
    jobject ref = nullptr;
    ~JniLocalRefGuard() {
        if (env != nullptr && ref != nullptr) {
            env->DeleteLocalRef(ref);
        }
    }
};

int32_t clamp_threads(int32_t requested, const CpuTopology &topo) {
    const int32_t max_safe = (topo.total_cores > 2) ? std::min(topo.total_cores - 1, 8) : std::max(1, topo.total_cores);
    if (requested <= 0) {
        return std::max(1, std::min(topo.recommended_threads, max_safe));
    }
    return std::max(1, std::min(requested, max_safe));
}

std::string read_gguf_str(struct gguf_context *ctx, const char *key) {
    int64_t idx = gguf_find_key(ctx, key);
    if (idx < 0) return "";
    if (gguf_get_kv_type(ctx, idx) != GGUF_TYPE_STRING) return "";
    const char *v = gguf_get_val_str(ctx, idx);
    return v ? std::string(v) : "";
}

int64_t read_gguf_u32_or_i32(struct gguf_context *ctx, const char *key) {
    int64_t idx = gguf_find_key(ctx, key);
    if (idx < 0) return -1;
    enum gguf_type t = gguf_get_kv_type(ctx, idx);
    if (t == GGUF_TYPE_UINT32) return static_cast<int64_t>(gguf_get_val_u32(ctx, idx));
    if (t == GGUF_TYPE_INT32) return static_cast<int64_t>(gguf_get_val_i32(ctx, idx));
    return -1;
}

/** Hands text to Kotlin. False when Kotlin wants no more, threw, or there is no memory left for the string. */
bool emit_text(JNIEnv *env, jobject callback, jmethodID on_token, const std::string &text, std::vector<jchar> &scratch) {
    jstring jtext = utf8_to_jstring_with_buf(env, text, scratch);
    const jboolean keep_going = jtext != nullptr ? env->CallBooleanMethod(callback, on_token, jtext) : JNI_FALSE;
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        if (jtext != nullptr) env->DeleteLocalRef(jtext);
        return false;
    }
    if (jtext != nullptr) env->DeleteLocalRef(jtext);
    return keep_going == JNI_TRUE;
}

jint generate_internal(
        JNIEnv *env,
        jlong reply_number,
        std::vector<common_chat_msg> &messages,                 // an assistant's message at the end is a reply to go on with
        const std::vector<std::vector<std::string>> &photo_ids, // of each message, or empty
        jint max_new_tokens,
        jlong timeout_millis,
        jfloat temperature,
        jfloat top_p,
        jint top_k,
        jfloat repeat_penalty,
        jint seed,
        jboolean enable_thinking,
        jboolean enable_prefix_cache,
        jobject callback
) {
    if (messages.empty()) return STATUS_INVALID_ARG;
    // Without a callback nobody waits for an answer: only read what comes before the newest message, so that the reply
    // to it can start sooner. The numbers of the last real reply stay as they are.
    const bool read_ahead = callback == nullptr;
    auto &s = state();
    std::lock_guard<std::mutex> lock(s.mutex);
    if (!read_ahead) {
        s.clear_last_error();
        s.last_prompt_tokens = 0;
        s.last_prefix_reused_tokens = 0;
        s.last_decode_tokens = 0;
        s.last_requested_budget = std::max(1, static_cast<int32_t>(max_new_tokens));
        s.last_effective_budget = 0;
        s.last_available_context = 0;
        s.last_prompt_eval_ms = 0;
        s.last_ttft_ms = 0;
        s.last_decode_ms = 0;
    }

    if (!s.model || !s.ctx) {
        s.set_last_error("Model is not loaded");
        return STATUS_NOT_LOADED;
    }
    s.stop_signal.begin(reply_number);
    const elvyn::CoreRunner::Session cores_session(s.cores);
    // Reading ahead is a favour, so it is the first thing to go when the phone gets warm.
    const auto too_hot = [&] { return s.cores.heat() >= (read_ahead ? elvyn::kHeatModerate : elvyn::kHeatCritical); };

    JniLocalRefGuard cb_cls_guard;
    jmethodID on_token = nullptr;
    if (!read_ahead) {
        jclass cb_cls = env->GetObjectClass(callback);
        cb_cls_guard.env = env;
        cb_cls_guard.ref = cb_cls;
        on_token = env->GetMethodID(cb_cls, "onToken", "(Ljava/lang/String;)Z");
        if (!on_token) {
            s.set_last_error("Missing onToken JNI callback");
            return STATUS_INVALID_ARG;
        }
    }

    try {
        const std::string begun = read_ahead ? std::string() : elvyn::take_begun_reply(messages);
        std::vector<elvyn::PhotoMark> marks;
        std::vector<common_chat_msg> with_marks;
        if (!photo_ids.empty()) {
            with_marks = messages;
            for (size_t m = 0; m < std::min(photo_ids.size(), messages.size()); ++m) {
                std::string before_text;
                for (const auto &id : photo_ids[m]) {
                    auto photo = s.photos.find(id);
                    if (photo == nullptr || marks.size() == elvyn::PhotoShelf::kMost) {
                        if (!read_ahead) s.set_last_error("A photo of this chat has not been read");
                        return STATUS_PHOTO_MISSING;
                    }
                    marks.push_back({elvyn::new_photo_mark(), std::move(photo)});
                    before_text += marks.back().mark;
                }
                with_marks[m].content = before_text + with_marks[m].content;
            }
        }
        std::vector<std::string> template_warnings;
        const common_chat_prompt rendered = elvyn::render_prompt(
                s.chat_templates.get(), marks.empty() ? messages : with_marks, enable_thinking == JNI_TRUE, &template_warnings);
        for (const auto &w : template_warnings) {
            LOGW("%s", w.c_str());
        }

        const llama_vocab *vocab = llama_model_get_vocab(s.model);
        elvyn::Prompt prompt = elvyn::tokenize_prompt(vocab, rendered, marks);
        const bool opened = elvyn::opens_thinking(rendered);
        if (!begun.empty()) prompt.add_text(vocab, opened ? elvyn::kCloseThinking + begun : begun);
        if (read_ahead) {
            if (prompt.question_start == 0 || enable_prefix_cache != JNI_TRUE) return STATUS_OK;
            prompt.cut(prompt.question_start);
        }
        const std::vector<llama_token> &prompt_tokens = prompt.tokens;
        if (prompt_tokens.empty()) {
            s.set_last_error("Tokenized prompt is empty");
            return STATUS_INVALID_ARG;
        }
        const int32_t max_prompt = s.n_ctx - kOverflowHeadroom - 16;
        if (static_cast<int32_t>(prompt_tokens.size()) > max_prompt) {
            if (read_ahead) return STATUS_CONTEXT_OVERFLOW;
            s.last_prompt_tokens = static_cast<int32_t>(prompt_tokens.size());
            s.set_last_error("Prompt exceeds active context limit");
            return STATUS_CONTEXT_OVERFLOW;
        }

        if (s.stop_signal.stopped()) return STATUS_CANCELLED; // Nothing was read, so the cache is still right.

        // Read only what the previous prompt did not already cover.
        size_t prefill_start = 0;
        std::vector<size_t> save_points;
        if (enable_prefix_cache == JNI_TRUE) {
            prefill_start = s.prompt_cache.reuse(s.ctx, prompt_tokens, prompt.pos);
            save_points = elvyn::PromptCache::save_points(s.ctx, prompt_tokens.size(), prompt.question_start);
            for (size_t &point : save_points) {
                if (const auto *photo = prompt.photo_at(point)) point = photo->begin; // nothing can start inside a photo
            }
        } else {
            s.prompt_cache.clear(s.ctx);
        }
        if (!read_ahead) s.last_prefix_reused_tokens = static_cast<int32_t>(prefill_start);

        const auto t_prefill_start = std::chrono::steady_clock::now();
        const size_t batch_step = static_cast<size_t>(std::max(64, s.active_batch));
        common_batch batch(s.ctx);
        auto next_save = save_points.begin();
        // Keeps what was read completely. A photo that was only begun does not count.
        const auto interrupted_at = [&](size_t i) {
            if (const auto *photo = prompt.photo_at(i)) i = photo->begin;
            s.prompt_cache.set_interrupted({prompt_tokens.begin(), prompt_tokens.begin() + static_cast<std::ptrdiff_t>(i)}, prompt.pos[i]);
        };
        for (size_t i = prefill_start, chunk = 0; i < prompt_tokens.size(); i += chunk) {
            if (s.stop_signal.stopped()) {
                interrupted_at(i);
                return STATUS_CANCELLED;
            }
            if (too_hot()) {
                interrupted_at(i);
                return STATUS_TOO_HOT;
            }
            batch.clear();
            while (next_save != save_points.end() && *next_save <= i) ++next_save;
            const size_t stop = next_save != save_points.end() ? *next_save : prompt_tokens.size();
            chunk = std::min(batch_step, prompt.run_length(i, stop));
            elvyn::add_to_batch(batch, prompt, i, chunk);
            const int32_t rc = s.cores.process(batch);
            if (rc != 0) {
                // After a Stop, the next message starts from what was read so far instead of from nothing.
                if (rc == kDecodeAborted) {
                    interrupted_at(i);
                } else {
                    s.clear_kv_cache_locked();
                }
                if (!s.stop_signal.stopped()) {
                    s.set_last_error("Prefill decode failed with llama_process rc=" + std::to_string(rc));
                }
                return s.stop_signal.stopped() ? STATUS_CANCELLED : STATUS_DECODE_FAILED;
            }
            if (next_save != save_points.end() && i + chunk == *next_save) s.prompt_cache.save(s.ctx, *next_save);
        }
        const auto t_prefill_end = std::chrono::steady_clock::now();
        if (read_ahead) {
            LOGI("Read ahead: %zu tokens, %zu of them known already, in %lld ms", prompt_tokens.size(), prefill_start,
                 static_cast<long long>(std::chrono::duration_cast<std::chrono::milliseconds>(t_prefill_end - t_prefill_start).count()));
            s.prompt_cache.set_tokens(std::move(prompt.tokens));
            return STATUS_OK;
        }
        s.last_prompt_tokens = static_cast<int32_t>(prompt_tokens.size());
        s.last_prompt_eval_ms = std::chrono::duration_cast<std::chrono::milliseconds>(t_prefill_end - t_prefill_start).count();

        std::vector<llama_token> decoded_history = prompt_tokens;
        decoded_history.reserve(prompt_tokens.size() + std::max(0, std::min<int32_t>(max_new_tokens, 512)));

        elvyn::SamplerSettings sampling;
        sampling.temperature = temperature;
        sampling.top_p = top_p;
        sampling.top_k = top_k;
        sampling.repeat_penalty = repeat_penalty;
        if (seed >= 0) sampling.seed = static_cast<uint32_t>(seed);
        elvyn::Sampler sampler(vocab, sampling);

        llama_pos cur_pos = prompt.pos.back();
        auto cells = static_cast<int32_t>(prompt_tokens.size()); // a photo takes more of them than positions
        const int32_t requested_budget = std::max(1, max_new_tokens);
        const int32_t available_budget = s.n_ctx - cells - kOverflowHeadroom;
        if (available_budget <= 0) {
            s.prompt_cache.set_tokens(std::move(decoded_history));
            s.set_last_error("No context remains for generation");
            return STATUS_CONTEXT_OVERFLOW;
        }
        const int32_t budget = std::min(requested_budget, available_budget);
        s.last_requested_budget = requested_budget;
        s.last_effective_budget = budget;
        s.last_available_context = available_budget;
        int32_t generated = 0;
        elvyn::Utf8Stream utf8;
        bool first_token_recorded = false;
        jint exit_code = STATUS_OK;
        const auto t_decode_start = std::chrono::steady_clock::now();

        bool model_end = false;
        bool context_end = false;
        bool context_broken = false;
        const auto generation_start = std::chrono::steady_clock::now();
        // Without this the thinking would be shown as the answer.
        if (opened && begun.empty() && !emit_text(env, callback, on_token, "<think>", s.utf16_scratch)) {
            exit_code = STATUS_CANCELLED;
        }
        for (int32_t step = 0; step < budget && exit_code == STATUS_OK; ++step) {
            if (timeout_millis > 0 && std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - generation_start).count() >= timeout_millis) {
                exit_code = STATUS_TIMEOUT;
                s.set_last_error("Generation time limit reached");
                break;
            }
            if (s.stop_signal.stopped()) {
                exit_code = STATUS_CANCELLED;
                break;
            }
            if (too_hot()) {
                exit_code = STATUS_TOO_HOT;
                break;
            }

            const llama_token tok = sampler.next(s.ctx);

            if (llama_vocab_is_eog(vocab, tok)) {
                model_end = true;
                break;
            }

            const std::string text = utf8.push(common_token_to_piece(s.ctx, tok));
            if (!text.empty()) {
                if (!first_token_recorded) {
                    const auto t_first = std::chrono::steady_clock::now();
                    s.last_ttft_ms = std::chrono::duration_cast<std::chrono::milliseconds>(t_first - t_prefill_start).count();
                    first_token_recorded = true;
                }
                if (!emit_text(env, callback, on_token, text, s.utf16_scratch)) {
                    exit_code = STATUS_CANCELLED;
                    break;
                }
            }

            generated++;
            if (cells + 1 >= s.n_ctx - kOverflowHeadroom) {
                context_end = true;
                break;
            }

            batch.clear();
            batch.add(tok, cur_pos, 0, true);
            cur_pos++;
            cells++;
            const int32_t rc = s.cores.process(batch);
            if (rc != 0) {
                context_broken = rc != kDecodeAborted;
                if (!s.stop_signal.stopped()) {
                    s.set_last_error("Token decode failed with llama_process rc=" + std::to_string(rc));
                }
                exit_code = s.stop_signal.stopped() ? STATUS_CANCELLED : STATUS_DECODE_FAILED;
                break;
            }
            decoded_history.push_back(tok);
        }

        const auto t_decode_end = std::chrono::steady_clock::now();
        s.last_decode_tokens = generated;
        s.last_decode_ms = std::chrono::duration_cast<std::chrono::milliseconds>(t_decode_end - t_decode_start).count();
        if (!first_token_recorded) {
            s.last_ttft_ms = s.last_prompt_eval_ms;
        }

        // The reply can end in the middle of a character. That is no reason to fail it.
        const std::string cut_off = utf8.finish();
        if (!cut_off.empty() && exit_code == STATUS_OK && !emit_text(env, callback, on_token, cut_off, s.utf16_scratch)) {
            exit_code = STATUS_CANCELLED;
        }

        if (context_broken) {
            s.clear_kv_cache_locked();
        } else if (exit_code != STATUS_OK) {
            // Stopped or out of time. A Stop can land in the middle of a token, so its half-written part is not kept.
            const auto written = static_cast<llama_pos>(decoded_history.size() - prompt_tokens.size());
            s.prompt_cache.set_interrupted(std::move(decoded_history), prompt.pos.back() + written);
        } else if (enable_prefix_cache == JNI_TRUE) {
            s.prompt_cache.set_tokens(std::move(decoded_history));
        }

        LOGI("Generation finished (ABI=%s): rc=%d prompt_tok=%d reused=%d snapshots=%zuB prefill_ms=%lld decode_tok=%d decode_ms=%lld kv=%s heat=%d cores=[%s]",
             ELVYN_ANDROID_ABI, exit_code, s.last_prompt_tokens, s.last_prefix_reused_tokens, s.prompt_cache.snapshot_bytes(),
             static_cast<long long>(s.last_prompt_eval_ms), s.last_decode_tokens,
             static_cast<long long>(s.last_decode_ms), s.active_kv_type.c_str(), s.cores.heat(), s.cores.describe().c_str());
        if (exit_code != STATUS_OK) return exit_code;
        if (model_end) return STATUS_OK;
        if (context_end || available_budget < requested_budget) return STATUS_CONTEXT_LIMIT;
        return generated >= budget ? STATUS_MAX_TOKENS : STATUS_OK;
    } catch (const std::exception &e) {
        s.clear_kv_cache_locked();
        LOGE("generate_internal threw std::exception: %s", e.what());
        s.set_last_error(std::string("Native generation exception: ") + e.what());
        return STATUS_DECODE_FAILED;
    } catch (...) {
        s.clear_kv_cache_locked();
        LOGE("generate_internal threw unknown exception");
        s.set_last_error("Unknown native generation exception");
        return STATUS_DECODE_FAILED;
    }
}

/** Copies the prompt out of its Java strings. False when there is no memory left for it. */
bool read_messages(JNIEnv *env, jobjectArray jroles, jobjectArray jcontents, std::vector<common_chat_msg> &messages) {
    try {
        const jsize n = env->GetArrayLength(jroles);
        messages.reserve(static_cast<size_t>(n));
        for (jsize i = 0; i < n; ++i) {
            auto jrole = static_cast<jstring>(env->GetObjectArrayElement(jroles, i));
            auto jcontent = static_cast<jstring>(env->GetObjectArrayElement(jcontents, i));
            common_chat_msg m;
            m.role = jstring_to_utf8_safe(env, jrole);
            m.content = jstring_to_utf8_safe(env, jcontent);
            if (jrole) env->DeleteLocalRef(jrole);
            if (jcontent) env->DeleteLocalRef(jcontent);
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                return false;
            }
            if (m.role.empty()) m.role = "user";
            messages.push_back(std::move(m));
        }
        return true;
    } catch (const std::bad_alloc &) {
        return false;
    }
}

void init_backend_locked(ElvynNativeState &s) {
    if (s.backend_initialized.load()) return;
    llama_log_set(elvyn_llama_log_callback, nullptr);
    const bool fast = elvyn::can_use_fast_cpu() && elvyn::use_fast_cpu("libelvyn_fast.so");
    llama_backend_init();
    s.backend_initialized.store(true);
    LOGI("ELVYN llama backend initialized (ABI=%s, fast CPU library=%d)", ELVYN_ANDROID_ABI, fast ? 1 : 0);
}

} // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeInit(JNIEnv *, jobject) {
    auto &s = state();
    std::lock_guard<std::mutex> lock(s.mutex);
    init_backend_locked(s);
}

JNIEXPORT jboolean JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeIsModelLoaded(JNIEnv *, jobject) {
    return state().model_loaded.load() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeGetTopologyJson(JNIEnv *env, jobject) {
    const CpuTopology t = detect_cpu_topology();
    std::ostringstream oss;
    oss << "{"
        << "\"abi\":\"" << json_escape(ELVYN_ANDROID_ABI) << "\","
        << "\"totalCores\":" << t.total_cores << ","
        << "\"perfCores\":" << t.perf_cores << ","
        << "\"efficiencyCores\":" << t.eff_cores << ","
        << "\"maxFreqKhz\":" << t.max_freq_khz << ","
        << "\"minFreqKhz\":" << t.min_freq_khz << ","
        << "\"recommendedThreads\":" << t.recommended_threads << ","
        << "\"kleidiAiEnabled\":" << (elvyn::kleidiai_in_use() ? "true" : "false")
        << "}";
    return utf8_to_jstring_safe(env, oss.str());
}

JNIEXPORT jstring JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeGetLastErrorMessage(JNIEnv *env, jobject) {
    return utf8_to_jstring_safe(env, state().get_last_error());
}

JNIEXPORT jstring JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeSystemInfo(JNIEnv *env, jobject) {
    const char *info = llama_print_system_info();
    return utf8_to_jstring_safe(env, info ? info : "unknown");
}

JNIEXPORT jlong JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeGetCurrentRssMb(JNIEnv *, jobject) {
    return read_rss_mb_from_proc("VmRSS:");
}

JNIEXPORT jlong JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeGetPeakRssMb(JNIEnv *, jobject) {
    return read_rss_mb_from_proc("VmHWM:");
}

JNIEXPORT jstring JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeInspectGguf(JNIEnv *env, jobject, jstring jpath) {
    auto &s = state();
    s.clear_last_error();
    if (!jpath) return utf8_to_jstring_safe(env, "{\"error\":\"null path\"}");
    try {
        const std::string path = jstring_to_utf8_safe(env, jpath);
        if (path.empty()) return utf8_to_jstring_safe(env, "{\"error\":\"path decode failed\"}");

        struct gguf_init_params params{};
        params.no_alloc = true;
        params.ctx = nullptr;
        GgufContextGuard guard;
        guard.ctx = gguf_init_from_file(path.c_str(), params);

        if (!guard.ctx) {
            s.set_last_error("gguf_init_from_file returned null for selected file");
            return utf8_to_jstring_safe(env, "{\"error\":\"failed to parse GGUF header\"}");
        }

        const uint32_t version = gguf_get_version(guard.ctx);
        const int64_t n_tensors = gguf_get_n_tensors(guard.ctx);
        const int64_t n_kv = gguf_get_n_kv(guard.ctx);
        const std::string arch = read_gguf_str(guard.ctx, "general.architecture");
        const std::string name = read_gguf_str(guard.ctx, "general.name");
        const std::string license = read_gguf_str(guard.ctx, "general.license");
        const std::string chat_template = read_gguf_str(guard.ctx, "tokenizer.chat_template");
        const std::string tok_model = read_gguf_str(guard.ctx, "tokenizer.ggml.model");
        const int64_t ftype = read_gguf_u32_or_i32(guard.ctx, "general.file_type");
        const int64_t ctx_len = arch.empty() ? -1 : read_gguf_u32_or_i32(guard.ctx, (arch + ".context_length").c_str());
        const int64_t emb_len = arch.empty() ? -1 : read_gguf_u32_or_i32(guard.ctx, (arch + ".embedding_length").c_str());
        const int64_t block_cnt = arch.empty() ? -1 : read_gguf_u32_or_i32(guard.ctx, (arch + ".block_count").c_str());

        std::ostringstream oss;
        oss << "{"
            << "\"version\":" << version << ","
            << "\"tensorCount\":" << n_tensors << ","
            << "\"kvCount\":" << n_kv << ","
            << "\"architecture\":\"" << json_escape(arch) << "\","
            << "\"name\":\"" << json_escape(name) << "\","
            << "\"license\":\"" << json_escape(license) << "\","
            << "\"tokenizerModel\":\"" << json_escape(tok_model) << "\","
            << "\"hasChatTemplate\":" << (chat_template.empty() ? "false" : "true") << ","
            << "\"fileTypeCode\":" << ftype << ","
            << "\"contextLength\":" << ctx_len << ","
            << "\"embeddingLength\":" << emb_len << ","
            << "\"blockCount\":" << block_cnt
            << "}";
        return utf8_to_jstring_safe(env, oss.str());
    } catch (const std::exception &e) {
        s.set_last_error(std::string("GGUF inspection exception: ") + e.what());
        return utf8_to_jstring_safe(env, "{\"error\":\"" + json_escape(e.what()) + "\"}");
    } catch (...) {
        s.set_last_error("Unknown native exception inspecting GGUF");
        return utf8_to_jstring_safe(env, "{\"error\":\"unknown native exception\"}");
    }
}

JNIEXPORT jboolean JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeKnowsPhoto(JNIEnv *env, jobject, jstring jid) {
    auto &s = state();
    std::lock_guard<std::mutex> lock(s.mutex);
    return s.photos.find(jstring_to_utf8_safe(env, jid)) != nullptr ? JNI_TRUE : JNI_FALSE;
}

/** Reads one picture of width * height * 3 bytes with the photo reader of the loaded model and remembers the result. */
JNIEXPORT jint JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeReadPhoto(
        JNIEnv *env, jobject, jstring jid, jstring jreader, jbyteArray jrgb, jint width, jint height) {
    if (!jid || !jreader || !jrgb || width <= 0 || height <= 0) return STATUS_INVALID_ARG;
    if (static_cast<int64_t>(env->GetArrayLength(jrgb)) != static_cast<int64_t>(width) * height * 3) return STATUS_INVALID_ARG;
    auto &s = state();
    std::lock_guard<std::mutex> lock(s.mutex);
    s.clear_last_error();
    if (!s.model || !s.ctx) {
        s.set_last_error("Model is not loaded");
        return STATUS_NOT_LOADED;
    }
    try {
        std::vector<uint8_t> rgb(static_cast<size_t>(env->GetArrayLength(jrgb)));
        env->GetByteArrayRegion(jrgb, 0, static_cast<jsize>(rgb.size()), reinterpret_cast<jbyte *>(rgb.data()));
        const auto start = std::chrono::steady_clock::now();
        std::string why;
        auto photo = elvyn::read_photo(s.model, jstring_to_utf8_safe(env, jreader), jstring_to_utf8_safe(env, jid),
                                       rgb.data(), static_cast<uint32_t>(width), static_cast<uint32_t>(height), s.n_threads, &why);
        if (photo == nullptr) {
            s.set_last_error(why);
            return STATUS_DECODE_FAILED;
        }
        LOGI("Photo read: %dx%d, %d tokens, %lld ms", width, height, photo->n_tokens,
             static_cast<long long>(std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - start).count()));
        s.photos.put(std::move(photo));
        return STATUS_OK;
    } catch (const std::exception &e) {
        s.set_last_error(std::string("The photo could not be read: ") + e.what());
        return STATUS_DECODE_FAILED;
    }
}

// The model for search by meaning has its own lock and thread, so a search need not wait for a reply.
namespace {
std::mutex meaning_mutex;
std::unique_ptr<elvyn::MeaningModel> meaning_model;
} // namespace

JNIEXPORT jboolean JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeMeaningLoad(JNIEnv *env, jobject, jstring jpath, jint threads) {
    if (!jpath) return JNI_FALSE;
    if (auto &s = state(); !s.backend_initialized.load()) { // a running reply holds that lock
        std::lock_guard<std::mutex> lock(s.mutex);
        init_backend_locked(s);
    }
    std::lock_guard<std::mutex> lock(meaning_mutex);
    try {
        auto model = std::make_unique<elvyn::MeaningModel>();
        if (!model->load(jstring_to_utf8_safe(env, jpath), std::clamp<jint>(threads, 1, 8))) return JNI_FALSE;
        meaning_model = std::move(model);
        return JNI_TRUE;
    } catch (const std::exception &e) {
        LOGE("The search model does not load: %s", e.what());
        return JNI_FALSE;
    }
}

JNIEXPORT jbyteArray JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeMeaningOf(JNIEnv *env, jobject, jstring jtext) {
    if (!jtext) return nullptr;
    const std::string text = jstring_to_utf8_safe(env, jtext);
    std::lock_guard<std::mutex> lock(meaning_mutex);
    if (!meaning_model) return nullptr;
    try {
        const std::vector<int8_t> meaning = meaning_model->of(text);
        if (meaning.empty()) return nullptr;
        jbyteArray out = env->NewByteArray(static_cast<jsize>(meaning.size()));
        if (out != nullptr) env->SetByteArrayRegion(out, 0, static_cast<jsize>(meaning.size()), meaning.data());
        return out;
    } catch (const std::exception &) {
        return nullptr;
    }
}

JNIEXPORT void JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeMeaningFree(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(meaning_mutex);
    meaning_model.reset();
}

/** Prepares the downloaded picture model for this phone. Null when both files are there, otherwise what went wrong. */
JNIEXPORT jstring JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeBuildPictureFiles(
    JNIEnv *env, jobject, jstring jwords, jstring jletters, jstring jpainter, jstring jchecker, jstring jto_words, jstring jto_painter
) {
    std::string why;
    try {
        const elvyn::PictureDownload from{
            jstring_to_utf8_safe(env, jwords), jstring_to_utf8_safe(env, jletters),
            jstring_to_utf8_safe(env, jpainter), jstring_to_utf8_safe(env, jchecker),
        };
        if (elvyn::build_picture_files(from, {jstring_to_utf8_safe(env, jto_words), jstring_to_utf8_safe(env, jto_painter)}, &why)) return nullptr;
    } catch (const std::exception &e) {
        why = e.what();
    }
    LOGE("The picture model could not be prepared: %s", why.c_str());
    return utf8_to_jstring_safe(env, why.empty() ? "unknown error" : why);
}

/**
 * Makes one picture and puts its points into `jrgb`. Returns an elvyn::PictureEnd; the last error says more about a
 * failure. A listener that returns false stops it. It must not run beside a reply, because both use all fast cores.
 */
JNIEXPORT jint JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeMakePicture(
    JNIEnv *env, jobject, jstring jwords, jstring jpainter, jstring jtext, jlong seed, jbyteArray jrgb, jobject listener
) {
    auto &s = state();
    s.clear_last_error();
    const auto failed = [&](const std::string &why) {
        LOGE("No picture: %s", why.c_str());
        s.set_last_error(why);
        return static_cast<jint>(elvyn::PictureEnd::kFailed);
    };
    jclass type = listener ? env->GetObjectClass(listener) : nullptr;
    const jmethodID on_progress = type ? env->GetMethodID(type, "onProgress", "(II)Z") : nullptr;
    if (!on_progress) return failed("no listener");

    try {
        bool stopped = false;
        elvyn::PictureOrder order;
        order.words_file = jstring_to_utf8_safe(env, jwords);
        order.painter_file = jstring_to_utf8_safe(env, jpainter);
        order.text = jstring_to_utf8_safe(env, jtext);
        order.seed = static_cast<uint64_t>(seed);
        const CpuTopology topo = detect_cpu_topology();
        order.cores = {topo.total_cores, topo.perf_core_numbers};
        order.max_threads = clamp_threads(0, topo);
        order.stopped = [&] { return stopped; };
        order.heat = [&] { return s.cores.heat(); };
        order.progress = [&](int32_t done, int32_t all) {
            if (stopped) return;
            stopped = env->CallBooleanMethod(listener, on_progress, done, all) != JNI_TRUE;
            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                stopped = true;
            }
        };
        const elvyn::Picture picture = elvyn::make_picture(order);
        LOGI("Picture: end=%d, %.1f s, %d words, %s", static_cast<int>(picture.end), picture.seconds, picture.text_tokens, picture.setup.c_str());
        if (picture.end == elvyn::PictureEnd::kFailed) return failed(picture.why);
        if (picture.end == elvyn::PictureEnd::kDone) {
            if (env->GetArrayLength(jrgb) != static_cast<jsize>(picture.rgb.size())) return failed("no room for the picture");
            env->SetByteArrayRegion(jrgb, 0, static_cast<jsize>(picture.rgb.size()), reinterpret_cast<const jbyte *>(picture.rgb.data()));
        }
        return static_cast<jint>(picture.end);
    } catch (const std::exception &e) {
        return failed(e.what());
    }
}

// Coco's own voice. It has its own lock and thread too, so it reads while the next words are written.
namespace {
std::mutex voice_mutex;
std::mutex voice_pointer_mutex; // held only for a moment, so a Stop need not wait for the sentence
std::shared_ptr<elvyn::VoiceModel> voice_model;

std::shared_ptr<elvyn::VoiceModel> current_voice() {
    std::lock_guard<std::mutex> lock(voice_pointer_mutex);
    return voice_model;
}

void set_voice(std::shared_ptr<elvyn::VoiceModel> voice) {
    std::lock_guard<std::mutex> lock(voice_pointer_mutex);
    voice_model.swap(voice);
}
} // namespace

// Samples per second, or 0 when it does not load.
JNIEXPORT jint JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeVoiceLoad(JNIEnv *env, jobject, jstring jpath) {
    if (!jpath) return 0;
    if (auto &s = state(); !s.backend_initialized.load()) { // a running reply holds that lock
        std::lock_guard<std::mutex> lock(s.mutex);
        init_backend_locked(s);
    }
    std::lock_guard<std::mutex> lock(voice_mutex);
    try {
        // Slow cores would only hold up the fast ones, which wait for them at every step.
        const auto fast = static_cast<int32_t>(detect_cpu_topology().perf_core_numbers.size());
        auto model = std::make_shared<elvyn::VoiceModel>();
        if (!model->load(jstring_to_utf8_safe(env, jpath), fast > 0 ? std::clamp(fast, 2, 4) : 4)) return 0;
        const jint rate = model->sample_rate();
        set_voice(std::move(model));
        return rate;
    } catch (const std::exception &e) {
        LOGE("The voice does not load: %s", e.what());
        return 0;
    }
}

// Null after a Stop, or when the text cannot be said.
JNIEXPORT jfloatArray JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeVoiceSay(JNIEnv *env, jobject, jstring jtext, jstring jlanguage, jstring jvoice,
                                                               jfloat speed, jint steps) {
    if (!jtext || !jlanguage || !jvoice) return nullptr;
    elvyn::VoiceModel::How how;
    const std::string text = jstring_to_utf8_safe(env, jtext);
    how.language = jstring_to_utf8_safe(env, jlanguage);
    how.voice = jstring_to_utf8_safe(env, jvoice);
    how.speed = speed;
    how.steps = std::clamp<jint>(steps, 1, 16);
    std::lock_guard<std::mutex> lock(voice_mutex);
    const auto model = current_voice();
    if (!model) return nullptr;
    try {
        model->resume();
        const std::vector<float> sound = model->say(text, how);
        if (sound.empty()) return nullptr;
        jfloatArray out = env->NewFloatArray(static_cast<jsize>(sound.size()));
        if (out != nullptr) env->SetFloatArrayRegion(out, 0, static_cast<jsize>(sound.size()), sound.data());
        return out;
    } catch (const std::exception &) {
        return nullptr;
    }
}

JNIEXPORT void JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeVoiceStop(JNIEnv *, jobject) {
    if (const auto model = current_voice()) model->stop();
}

JNIEXPORT void JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeVoiceFree(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(voice_mutex);
    set_voice(nullptr);
}

// What was read of the current chat, in memory of its own that nativeFree gives back. Java's own memory is too small for
// it. Null when it is not worth keeping or larger than `most` bytes.
JNIEXPORT jobject JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativePackChat(JNIEnv *env, jobject, jint least_tokens, jlong most) {
    auto &s = state();
    std::lock_guard<std::mutex> lock(s.mutex);
    if (!s.ctx) return nullptr;
    s.prompt_cache.settle(s.ctx);
    const size_t size = s.prompt_cache.packed_size(s.ctx, static_cast<size_t>(std::max(1, least_tokens)));
    if (size == 0 || most < 0 || size > static_cast<size_t>(most)) return nullptr;
    auto *bytes = static_cast<uint8_t *>(std::malloc(size));
    if (bytes == nullptr) return nullptr;
    jobject buffer = nullptr;
    try {
        if (s.prompt_cache.pack(s.ctx, bytes, size)) buffer = env->NewDirectByteBuffer(bytes, static_cast<jlong>(size));
    } catch (const std::exception &) {
        // the chat is then read again, as before
    }
    if (buffer == nullptr) std::free(bytes);
    return buffer;
}

JNIEXPORT jobject JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeAllocate(JNIEnv *env, jobject, jlong size) {
    if (size <= 0) return nullptr;
    void *bytes = std::malloc(static_cast<size_t>(size));
    if (bytes == nullptr) return nullptr;
    jobject buffer = env->NewDirectByteBuffer(bytes, size);
    if (buffer == nullptr) std::free(bytes);
    return buffer;
}

JNIEXPORT void JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeFree(JNIEnv *env, jobject, jobject buffer) {
    if (buffer != nullptr) std::free(env->GetDirectBufferAddress(buffer));
}

JNIEXPORT jboolean JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeUnpackChat(JNIEnv *env, jobject, jobject buffer) {
    auto &s = state();
    std::lock_guard<std::mutex> lock(s.mutex);
    if (!s.ctx || buffer == nullptr) return JNI_FALSE;
    const auto *bytes = static_cast<const uint8_t *>(env->GetDirectBufferAddress(buffer));
    const jlong size = env->GetDirectBufferCapacity(buffer);
    if (bytes == nullptr || size <= 0) return JNI_FALSE;
    try {
        return s.prompt_cache.unpack(s.ctx, bytes, static_cast<size_t>(size)) ? JNI_TRUE : JNI_FALSE;
    } catch (const std::exception &) {
        s.clear_kv_cache_locked();
        return JNI_FALSE;
    }
}

JNIEXPORT jint JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeLoadModel(
        JNIEnv *env,
        jobject,
        jstring jpath,
        jint requested_ctx,
        jint requested_threads,
        jboolean use_mmap,
        jint batch_size,
        jint ubatch_size,
        jboolean quantize_kv_cache,
        jint flash_attn_mode,
        jboolean copy_weights
) {
    if (!jpath) return STATUS_INVALID_ARG;
    auto &s = state();
    std::lock_guard<std::mutex> lock(s.mutex);
    s.clear_last_error();

    try {
        init_backend_locked(s);

        // Always release previous model/context BEFORE allocating the next (prevents double-peak RAM).
        s.release_model_locked();

        std::string path_str = jstring_to_utf8_safe(env, jpath);
        if (path_str.empty()) {
            s.set_last_error("Model path decoded empty");
            return STATUS_INVALID_ARG;
        }

        const auto t0 = std::chrono::steady_clock::now();

        llama_model_params mparams = llama_model_default_params();
        mparams.n_gpu_layers = 0; // CPU backend baseline; Vulkan disabled pending device benchmark.
        mparams.load_mode = (use_mmap == JNI_TRUE) ? LLAMA_LOAD_MODE_MMAP : LLAMA_LOAD_MODE_NONE; // Never blind mlock on mobile.
        // The copy is in a faster layout, but it stays in memory. Without it Android may drop parts of the file and read them again.
        // Gemma 4 keeps a table with a row per word. Only the rows of the words in the chat are read, straight from storage.
        mparams.lazy_mode = LLAMA_LAZY_MODE_ON;
        mparams.use_extra_bufts = copy_weights == JNI_TRUE;

        llama_model *model = llama_model_load_from_file(path_str.c_str(), mparams);
        if (!model) {
            LOGE("llama_model_load_from_file failed for selected GGUF");
            s.set_last_error("llama_model_load_from_file returned null (corrupt GGUF or unsupported quantization/architecture)");
            return STATUS_LOAD_FAILED;
        }
        s.model = model; // Owned from here on, so every failure below frees it.

        const int32_t trained_ctx = llama_model_n_ctx_train(model);
        int32_t effective_ctx = requested_ctx > 0 ? requested_ctx : 4096;
        if (trained_ctx > 0 && effective_ctx > trained_ctx) {
            effective_ctx = trained_ctx;
        }
        effective_ctx = std::max(512, std::min(effective_ctx, 32768));

        const CpuTopology topo = detect_cpu_topology();
        const int32_t threads = clamp_threads(requested_threads, topo);
        const int32_t eff_batch = std::max(64, std::min(static_cast<int32_t>(batch_size > 0 ? batch_size : 256), 1024));
        const int32_t eff_ubatch = std::max(32, std::min(static_cast<int32_t>(ubatch_size > 0 ? ubatch_size : 128), eff_batch));

        llama_context_params cparams = llama_context_default_params();
        cparams.n_ctx = static_cast<uint32_t>(effective_ctx);
        cparams.n_batch = static_cast<uint32_t>(eff_batch);
        cparams.n_ubatch = static_cast<uint32_t>(eff_ubatch);
        cparams.n_threads = threads;
        cparams.n_threads_batch = threads;

        enum llama_flash_attn_type fa_mode = LLAMA_FLASH_ATTN_TYPE_AUTO;
        if (flash_attn_mode == 1) fa_mode = LLAMA_FLASH_ATTN_TYPE_ENABLED;
        else if (flash_attn_mode == 0) fa_mode = LLAMA_FLASH_ATTN_TYPE_DISABLED;

        bool using_q8_kv = false;
        llama_context *ctx = nullptr;
        if (quantize_kv_cache == JNI_TRUE) {
            cparams.type_k = GGML_TYPE_Q8_0;
            cparams.type_v = GGML_TYPE_Q8_0;
            cparams.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_ENABLED;
            ctx = llama_init_from_model(model, cparams);
            if (ctx != nullptr) {
                using_q8_kv = true;
            } else {
                LOGW("Q8_0 KV cache init failed for this model; falling back safely to F16 KV cache");
            }
        }
        if (ctx == nullptr) {
            cparams.type_k = GGML_TYPE_F16;
            cparams.type_v = GGML_TYPE_F16;
            cparams.flash_attn_type = fa_mode;
            ctx = llama_init_from_model(model, cparams);
        }
        if (!ctx) {
            s.release_model_locked();
            LOGE("llama_init_from_model failed");
            s.set_last_error("Failed to allocate llama_context (insufficient RAM or incompatible context parameters)");
            return STATUS_CONTEXT_FAILED;
        }

        s.ctx = ctx;
        llama_set_abort_callback(ctx, abort_callback, &s.stop_signal);
        s.cores.attach(ctx, {topo.total_cores, topo.perf_core_numbers}, threads);
        try {
            s.chat_templates = common_chat_templates_init(model, "");
        } catch (const std::exception &e) {
            s.chat_templates.reset();
            LOGW("common_chat_templates_init failed (%s); falling back to ChatML", e.what());
        } catch (...) {
            s.chat_templates.reset();
            LOGW("common_chat_templates_init failed with unknown error; falling back to ChatML");
        }
        s.n_ctx = effective_ctx;
        s.n_threads = threads;
        s.active_batch = eff_batch;
        s.active_ubatch = eff_ubatch;
        s.active_use_mmap = (use_mmap == JNI_TRUE);
        s.active_flash_attn = (cparams.flash_attn_type == LLAMA_FLASH_ATTN_TYPE_ENABLED || (cparams.flash_attn_type == LLAMA_FLASH_ATTN_TYPE_AUTO && using_q8_kv));
        s.active_kv_type = using_q8_kv ? "Q8_0" : "F16";
        s.loaded_path = path_str;
        s.prompt_cache.clear(nullptr);
        s.model_loaded.store(true);

        const auto t1 = std::chrono::steady_clock::now();
        s.last_load_ms = std::chrono::duration_cast<std::chrono::milliseconds>(t1 - t0).count();
        LOGI("Loaded model successfully (ABI=%s): n_ctx=%d threads=%d batch=%d/%d kv=%s mmap=%d load_ms=%lld",
             ELVYN_ANDROID_ABI, effective_ctx, threads, eff_batch, eff_ubatch,
             s.active_kv_type.c_str(), s.active_use_mmap ? 1 : 0, static_cast<long long>(s.last_load_ms));
        return STATUS_OK;
    } catch (const std::exception &e) {
        s.release_model_locked();
        LOGE("nativeLoadModel threw std::exception: %s", e.what());
        s.set_last_error(std::string("Native exception during load: ") + e.what());
        return STATUS_LOAD_FAILED;
    } catch (...) {
        s.release_model_locked();
        LOGE("nativeLoadModel threw unknown exception");
        s.set_last_error("Unknown native exception during model load");
        return STATUS_LOAD_FAILED;
    }
}

JNIEXPORT void JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeStopThrough(JNIEnv *, jobject, jlong reply_number) {
    state().stop_signal.stop_through(reply_number);
}

/** Any thread, any time: a reply that is running notices it before its next token. */
JNIEXPORT void JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeSetHeat(JNIEnv *, jobject, jint heat) {
    state().cores.set_heat(heat);
}

/** Measures how fast the loaded model is on each choice of cores. The next reply reads its chat from the start. */
JNIEXPORT jstring JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeMeasureSpeedJson(
        JNIEnv *env, jobject, jlong reply_number, jint read_tokens, jint write_tokens) {
    auto &s = state();
    std::lock_guard<std::mutex> lock(s.mutex);
    if (!s.model || !s.ctx) return utf8_to_jstring_safe(env, "[]");
    s.stop_signal.begin(reply_number);
    std::ostringstream oss;
    oss << "[";
    try {
        s.clear_kv_cache_locked();
        const elvyn::CoreRunner::Session session(s.cores);
        const int32_t read = std::max(64, std::min(read_tokens, std::min(s.active_batch, s.n_ctx / 2)));
        const int32_t write = std::max(4, std::min(write_tokens, s.n_ctx / 4));
        bool first = true;
        for (const auto &m : s.cores.measure(read, write)) {
            oss << (first ? "" : ",") << "{\"name\":\"" << json_escape(m.name) << "\",\"read\":" << m.read_per_second
                << ",\"write\":" << m.write_per_second << "}";
            first = false;
        }
    } catch (const std::exception &e) {
        LOGE("nativeMeasureSpeedJson threw std::exception: %s", e.what());
        s.set_last_error(std::string("Speed check failed: ") + e.what());
    }
    s.clear_kv_cache_locked();
    oss << "]";
    return utf8_to_jstring_safe(env, oss.str());
}

JNIEXPORT jint JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeGenerateMessages(
        JNIEnv *env,
        jobject,
        jlong reply_number,
        jobjectArray jroles,
        jobjectArray jcontents,
        jobjectArray jphotos, // for each message its photo ids, one per line, or null; null when there are none at all
        jint max_new_tokens,
        jlong timeout_millis,
        jfloat temperature,
        jfloat top_p,
        jint top_k,
        jfloat repeat_penalty,
        jint seed,
        jboolean enable_thinking,
        jboolean enable_prefix_cache,
        jobject callback
) {
    if (!jroles || !jcontents) return STATUS_INVALID_ARG;
    const jsize n_roles = env->GetArrayLength(jroles);
    if (n_roles <= 0 || n_roles != env->GetArrayLength(jcontents)) return STATUS_INVALID_ARG;

    std::vector<common_chat_msg> msgs;
    if (!read_messages(env, jroles, jcontents, msgs)) {
        state().set_last_error("Not enough memory to read the prompt");
        return STATUS_CONTEXT_FAILED;
    }
    std::vector<std::vector<std::string>> photo_ids;
    if (jphotos != nullptr) {
        if (env->GetArrayLength(jphotos) != n_roles) return STATUS_INVALID_ARG;
        photo_ids.resize(static_cast<size_t>(n_roles));
        for (jsize i = 0; i < n_roles; ++i) {
            auto jids = static_cast<jstring>(env->GetObjectArrayElement(jphotos, i));
            if (jids == nullptr) continue;
            std::istringstream lines(jstring_to_utf8_safe(env, jids));
            for (std::string id; std::getline(lines, id);) photo_ids[static_cast<size_t>(i)].push_back(id);
            env->DeleteLocalRef(jids);
        }
    }
    return generate_internal(env, reply_number, msgs, photo_ids, max_new_tokens, timeout_millis, temperature, top_p, top_k, repeat_penalty, seed, enable_thinking, enable_prefix_cache, callback);
}

JNIEXPORT jstring JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeGetLastMetricsJson(JNIEnv *env, jobject) {
    auto &s = state();
    std::lock_guard<std::mutex> lock(s.mutex);
    std::ostringstream oss;
    oss << "{"
        << "\"loadTimeMs\":" << s.last_load_ms << ","
        << "\"promptTokens\":" << s.last_prompt_tokens << ","
        << "\"prefixReusedTokens\":" << s.last_prefix_reused_tokens << ","
        << "\"decodeTokens\":" << s.last_decode_tokens << ","
        << "\"requestedOutputBudget\":" << s.last_requested_budget << ","
        << "\"effectiveOutputBudget\":" << s.last_effective_budget << ","
        << "\"availableContext\":" << s.last_available_context << ","
        << "\"promptEvalMs\":" << s.last_prompt_eval_ms << ","
        << "\"ttftMs\":" << s.last_ttft_ms << ","
        << "\"decodeMs\":" << s.last_decode_ms << ","
        << "\"peakRssMb\":" << read_rss_mb_from_proc("VmHWM:") << ","
        << "\"currentRssMb\":" << read_rss_mb_from_proc("VmRSS:") << ","
        << "\"contextLength\":" << s.n_ctx << ","
        << "\"threads\":" << s.n_threads << ","
        << "\"writingCores\":\"" << json_escape(elvyn::setup_name(s.cores.writing_setup())) << "\","
        << "\"coreSpeeds\":\"" << json_escape(s.cores.describe()) << "\","
        << "\"batchSize\":" << s.active_batch << ","
        << "\"ubatchSize\":" << s.active_ubatch << ","
        << "\"kvCacheType\":\"" << json_escape(s.active_kv_type) << "\","
        << "\"flashAttentionEnabled\":" << (s.active_flash_attn ? "true" : "false") << ","
        << "\"useMmap\":" << (s.active_use_mmap ? "true" : "false") << ","
        << "\"modelLoaded\":" << ((s.model != nullptr && s.ctx != nullptr) ? "true" : "false")
        << "}";
    return utf8_to_jstring_safe(env, oss.str());
}

JNIEXPORT void JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeUnload(JNIEnv *, jobject) {
    auto &s = state();
    std::lock_guard<std::mutex> lock(s.mutex);
    s.release_model_locked();
    LOGI("Unloaded model and freed native context");
}

JNIEXPORT void JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeShutdown(JNIEnv *, jobject) {
    auto &s = state();
    std::lock_guard<std::mutex> lock(s.mutex);
    s.release_model_locked();
    if (s.backend_initialized.load()) {
        llama_backend_free();
        s.backend_initialized.store(false);
    }
}

} // extern "C"
