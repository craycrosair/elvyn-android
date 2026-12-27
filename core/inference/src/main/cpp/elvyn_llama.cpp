#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstring>
#include <exception>
#include <mutex>
#include <sstream>
#include <string>
#include <unistd.h>
#include <vector>

#ifndef ELVYN_ANDROID_ABI
#define ELVYN_ANDROID_ABI "unknown"
#endif

#ifndef GGML_CPU_KLEIDIAI
#define GGML_CPU_KLEIDIAI 0
#endif

#include "chat.h"
#include "common.h"
#include "gguf.h"
#include "llama.h"
#include "sampling.h"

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
constexpr jint STATUS_OUTPUT_CORRUPT    = 10;
constexpr jint STATUS_TIMEOUT           = 11;

constexpr int kOverflowHeadroom = 8;

struct CpuTopology {
    int32_t total_cores = 1;
    int32_t perf_cores = 0;
    int32_t eff_cores = 0;
    int64_t max_freq_khz = 0;
    int64_t min_freq_khz = 0;
    int32_t recommended_threads = 2;
};

CpuTopology detect_cpu_topology() {
    CpuTopology topo;
    long online = sysconf(_SC_NPROCESSORS_ONLN);
    topo.total_cores = (online > 0) ? static_cast<int32_t>(online) : 1;

    std::vector<int64_t> max_freqs;
    for (int cpu = 0; cpu < std::min(topo.total_cores, 32); ++cpu) {
        char path[128];
        std::snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", cpu);
        FILE *fp = std::fopen(path, "r");
        if (!fp) continue;
        long long freq = 0;
        if (std::fscanf(fp, "%lld", &freq) == 1 && freq > 0) {
            max_freqs.push_back(static_cast<int64_t>(freq));
        }
        std::fclose(fp);
    }

    if (!max_freqs.empty()) {
        const auto [mn, mx] = std::minmax_element(max_freqs.begin(), max_freqs.end());
        topo.min_freq_khz = *mn;
        topo.max_freq_khz = *mx;
        if (*mx > *mn) {
            const int64_t threshold = (*mx * 85) / 100;
            for (int64_t f : max_freqs) {
                if (f >= threshold) topo.perf_cores++;
                else topo.eff_cores++;
            }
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
    std::atomic<bool> abort_requested{false};

    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    common_chat_templates_ptr chat_templates;
    int32_t n_ctx = 0;
    int32_t n_threads = 4;
    int32_t active_batch = 256;
    int32_t active_ubatch = 128;
    bool active_use_mmap = true;
    bool active_flash_attn = false;
    std::string active_kv_type = "F16";
    std::string loaded_path;

    // Exact token sequence currently reflected inside llama_memory sequence 0.
    // Always cleared on model unload, decode error, or failed partial sequence removal.
    std::vector<llama_token> cached_tokens;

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
        cached_tokens.clear();
        if (ctx != nullptr) {
            llama_memory_t mem = llama_get_memory(ctx);
            if (mem != nullptr) {
                llama_memory_clear(mem, false);
            }
        }
    }

    void release_context_locked() {
        cached_tokens.clear();
        if (ctx != nullptr) {
            llama_free(ctx);
            ctx = nullptr;
        }
        n_ctx = 0;
        active_flash_attn = false;
        active_kv_type = "F16";
    }

    void release_model_locked() {
        release_context_locked();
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
    auto *flag = static_cast<std::atomic<bool> *>(data);
    return flag && flag->load(std::memory_order_relaxed);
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

bool is_valid_utf8(const std::string &s) {
    const auto *bytes = reinterpret_cast<const unsigned char *>(s.data());
    const size_t n = s.size();
    size_t i = 0;
    while (i < n) {
        unsigned char c = bytes[i];
        size_t len = 0;
        if ((c & 0x80) == 0x00) len = 1;
        else if ((c & 0xE0) == 0xC0) len = 2;
        else if ((c & 0xF0) == 0xE0) len = 3;
        else if ((c & 0xF8) == 0xF0) len = 4;
        else return false;
        if (i + len > n) return false;
        for (size_t j = 1; j < len; ++j) {
            if ((bytes[i + j] & 0xC0) != 0x80) return false;
        }
        if (len == 2 && c < 0xC2) return false;
        if (len == 3 && c == 0xE0 && bytes[i + 1] < 0xA0) return false;
        if (len == 3 && c == 0xED && bytes[i + 1] >= 0xA0) return false;
        if (len == 4 && c == 0xF0 && bytes[i + 1] < 0x90) return false;
        if (len == 4 && c > 0xF4) return false;
        if (len == 4 && c == 0xF4 && bytes[i + 1] >= 0x90) return false;
        i += len;
    }
    return true;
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

struct SamplerGuard {
    common_sampler *ptr = nullptr;
    ~SamplerGuard() {
        if (ptr != nullptr) {
            common_sampler_free(ptr);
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

std::string format_messages_fallback(const std::vector<common_chat_msg> &messages) {
    std::ostringstream oss;
    for (const auto &m : messages) {
        oss << "<|im_start|>" << m.role << "\n" << m.content << "<|im_end|>\n";
    }
    oss << "<|im_start|>assistant\n";
    return oss.str();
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

jint generate_internal(
        JNIEnv *env,
        const std::vector<common_chat_msg> &messages,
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
    if (messages.empty() || !callback) return STATUS_INVALID_ARG;
    auto &s = state();
    std::lock_guard<std::mutex> lock(s.mutex);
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

    if (!s.model || !s.ctx) {
        s.set_last_error("Model is not loaded");
        return STATUS_NOT_LOADED;
    }
    s.abort_requested.store(false, std::memory_order_relaxed);

    JniLocalRefGuard cb_cls_guard;
    jclass cb_cls = env->GetObjectClass(callback);
    cb_cls_guard.env = env;
    cb_cls_guard.ref = cb_cls;
    jmethodID on_token = env->GetMethodID(cb_cls, "onToken", "(Ljava/lang/String;)Z");
    if (!on_token) {
        s.set_last_error("Missing onToken JNI callback");
        return STATUS_INVALID_ARG;
    }

    try {
        std::string formatted_prompt;
        if (s.chat_templates && common_chat_templates_was_explicit(s.chat_templates.get())) {
            common_chat_templates_inputs inputs;
            inputs.messages = messages;
            inputs.add_generation_prompt = true;
            inputs.use_jinja = true;
            inputs.enable_thinking = (enable_thinking == JNI_TRUE);
            try {
                formatted_prompt = common_chat_templates_apply(s.chat_templates.get(), inputs).prompt.str();
            } catch (const std::exception &e) {
                LOGW("Jinja chat template failed (%s); retrying non-Jinja template detection", e.what());
                try {
                    inputs.use_jinja = false;
                    formatted_prompt = common_chat_templates_apply(s.chat_templates.get(), inputs).prompt.str();
                } catch (const std::exception &e2) {
                    LOGW("Non-Jinja chat template failed (%s); using ChatML fallback", e2.what());
                    formatted_prompt = format_messages_fallback(messages);
                }
            }
        } else {
            formatted_prompt = format_messages_fallback(messages);
        }

        const llama_vocab *vocab = llama_model_get_vocab(s.model);
        bool add_special = true;
        const llama_token bos_tok = llama_vocab_bos(vocab);
        if (bos_tok != LLAMA_TOKEN_NULL) {
            const std::string bos_piece = common_token_to_piece(vocab, bos_tok, true);
            if (!bos_piece.empty() && formatted_prompt.rfind(bos_piece, 0) == 0) {
                add_special = false;
            }
        }

        auto prompt_tokens = common_tokenize(s.ctx, formatted_prompt, add_special, true);
        if (prompt_tokens.empty()) {
            s.set_last_error("Tokenized prompt is empty");
            return STATUS_INVALID_ARG;
        }
        const int32_t max_prompt = s.n_ctx - kOverflowHeadroom - 16;
        if (static_cast<int32_t>(prompt_tokens.size()) > max_prompt) {
            s.set_last_error("Prompt exceeds active context limit");
            return STATUS_CONTEXT_OVERFLOW;
        }

        // Exact prefix KV-cache reuse with safe fallback to full clear for recurrent/hybrid architectures.
        llama_memory_t mem = llama_get_memory(s.ctx);
        size_t prefill_start = 0;
        if (enable_prefix_cache == JNI_TRUE && mem != nullptr && !s.cached_tokens.empty()) {
            const size_t max_common = std::min(s.cached_tokens.size(), prompt_tokens.size() - 1);
            size_t common = 0;
            while (common < max_common && s.cached_tokens[common] == prompt_tokens[common]) {
                ++common;
            }
            if (common > 0) {
                const llama_pos pos_min = llama_memory_seq_pos_min(mem, 0);
                const llama_pos pos_max = llama_memory_seq_pos_max(mem, 0);
                if (pos_min == 0 && pos_max >= static_cast<llama_pos>(common - 1)) {
                    if (llama_memory_seq_rm(mem, 0, static_cast<llama_pos>(common), -1)) {
                        prefill_start = common;
                    } else {
                        LOGI("KV partial removal unsupported by model memory; clearing cache");
                        llama_memory_clear(mem, false);
                        s.cached_tokens.clear();
                    }
                } else {
                    llama_memory_clear(mem, false);
                    s.cached_tokens.clear();
                }
            } else {
                llama_memory_clear(mem, false);
                s.cached_tokens.clear();
            }
        } else {
            if (mem != nullptr) {
                llama_memory_clear(mem, false);
            }
            s.cached_tokens.clear();
        }
        s.last_prefix_reused_tokens = static_cast<int32_t>(prefill_start);

        const auto t_prefill_start = std::chrono::steady_clock::now();
        const size_t batch_step = static_cast<size_t>(std::max(64, s.active_batch));
        common_batch batch(s.ctx);
        for (size_t i = prefill_start; i < prompt_tokens.size(); i += batch_step) {
            if (s.abort_requested.load(std::memory_order_relaxed)) {
                s.clear_kv_cache_locked();
                return STATUS_CANCELLED;
            }
            batch.clear();
            const size_t chunk = std::min<size_t>(batch_step, prompt_tokens.size() - i);
            for (size_t j = 0; j < chunk; ++j) {
                const bool want_logit = (i + j == prompt_tokens.size() - 1);
                batch.add(prompt_tokens[i + j], static_cast<llama_pos>(i + j), 0, want_logit);
            }
            const int32_t rc = llama_process(s.ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get());
            if (rc != 0) {
                s.clear_kv_cache_locked();
                if (!s.abort_requested.load()) {
                    s.set_last_error("Prefill decode failed with llama_process rc=" + std::to_string(rc));
                }
                return s.abort_requested.load() ? STATUS_CANCELLED : STATUS_DECODE_FAILED;
            }
        }
        const auto t_prefill_end = std::chrono::steady_clock::now();
        s.last_prompt_tokens = static_cast<int32_t>(prompt_tokens.size());
        s.last_prompt_eval_ms = std::chrono::duration_cast<std::chrono::milliseconds>(t_prefill_end - t_prefill_start).count();

        std::vector<llama_token> decoded_history = prompt_tokens;
        decoded_history.reserve(prompt_tokens.size() + std::max(0, std::min<int32_t>(max_new_tokens, 512)));

        common_params_sampling sparams;
        sparams.temp = temperature;
        sparams.top_p = top_p;
        sparams.top_k = top_k;
        sparams.penalty_repeat = repeat_penalty;
        if (seed >= 0) {
            sparams.seed = static_cast<uint32_t>(seed);
        }
        SamplerGuard sampler;
        sampler.ptr = common_sampler_init(s.model, sparams);
        if (!sampler.ptr) {
            s.cached_tokens = std::move(decoded_history);
            s.set_last_error("Failed to initialize sampler");
            return STATUS_CONTEXT_FAILED;
        }

        llama_pos cur_pos = static_cast<llama_pos>(prompt_tokens.size());
        const int32_t requested_budget = std::max(1, max_new_tokens);
        const int32_t available_budget = s.n_ctx - cur_pos - kOverflowHeadroom;
        if (available_budget <= 0) {
            s.cached_tokens = std::move(decoded_history);
            s.set_last_error("No context remains for generation");
            return STATUS_CONTEXT_OVERFLOW;
        }
        const int32_t budget = std::min(requested_budget, available_budget);
        s.last_requested_budget = requested_budget;
        s.last_effective_budget = budget;
        s.last_available_context = available_budget;
        int32_t generated = 0;
        std::string utf8_buffer;
        bool first_token_recorded = false;
        jint exit_code = STATUS_OK;
        const auto t_decode_start = std::chrono::steady_clock::now();

        bool model_end = false;
        bool context_end = false;
        const auto generation_start = std::chrono::steady_clock::now();
        for (int32_t step = 0; step < budget; ++step) {
            if (timeout_millis > 0 && std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - generation_start).count() >= timeout_millis) {
                exit_code = STATUS_TIMEOUT;
                s.set_last_error("Generation time limit reached");
                break;
            }
            if (s.abort_requested.load(std::memory_order_relaxed)) {
                exit_code = STATUS_CANCELLED;
                break;
            }

            const llama_token tok = common_sampler_sample(sampler.ptr, s.ctx, -1);
            common_sampler_accept(sampler.ptr, tok, true);

            if (llama_vocab_is_eog(vocab, tok)) {
                model_end = true;
                break;
            }

            utf8_buffer += common_token_to_piece(s.ctx, tok);
            if (is_valid_utf8(utf8_buffer)) {
                if (!first_token_recorded) {
                    const auto t_first = std::chrono::steady_clock::now();
                    s.last_ttft_ms = std::chrono::duration_cast<std::chrono::milliseconds>(t_first - t_prefill_start).count();
                    first_token_recorded = true;
                }
                jstring jtok = utf8_to_jstring_with_buf(env, utf8_buffer, s.utf16_scratch);
                jboolean keep_going = env->CallBooleanMethod(callback, on_token, jtok);
                env->DeleteLocalRef(jtok);
                utf8_buffer.clear();
                if (env->ExceptionCheck()) {
                    env->ExceptionClear();
                    exit_code = STATUS_CANCELLED;
                    break;
                }
                if (!keep_going) {
                    exit_code = STATUS_CANCELLED;
                    break;
                }
            }

            generated++;
            if (cur_pos + 1 >= s.n_ctx - kOverflowHeadroom) {
                context_end = true;
                break;
            }

            batch.clear();
            batch.add(tok, cur_pos, 0, true);
            cur_pos++;
            const int32_t rc = llama_process(s.ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get());
            if (rc != 0) {
                s.clear_kv_cache_locked();
                if (!s.abort_requested.load()) {
                    s.set_last_error("Token decode failed with llama_process rc=" + std::to_string(rc));
                }
                exit_code = s.abort_requested.load() ? STATUS_CANCELLED : STATUS_DECODE_FAILED;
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

        bool output_corrupt = false;
        if (!utf8_buffer.empty()) {
            output_corrupt = true;
            const std::string replacement = "\xEF\xBF\xBD";
            jstring jtail = utf8_to_jstring_with_buf(env, replacement, s.utf16_scratch);
            jboolean keep_going = env->CallBooleanMethod(callback, on_token, jtail);
            env->DeleteLocalRef(jtail);
            utf8_buffer.clear();
            if (env->ExceptionCheck() || !keep_going) {
                if (env->ExceptionCheck()) env->ExceptionClear();
                exit_code = STATUS_CANCELLED;
            }
        }

        if (exit_code == STATUS_OK && !output_corrupt && enable_prefix_cache == JNI_TRUE) {
            s.cached_tokens = std::move(decoded_history);
        } else if (exit_code != STATUS_OK || output_corrupt) {
            // Keep KV cache strictly coherent: reset after cancel/error/timeout/corrupt output.
            s.clear_kv_cache_locked();
        }

        LOGI("Generation finished (ABI=%s): rc=%d prompt_tok=%d reused=%d prefill_ms=%lld decode_tok=%d decode_ms=%lld kv=%s",
             ELVYN_ANDROID_ABI, exit_code, s.last_prompt_tokens, s.last_prefix_reused_tokens,
             static_cast<long long>(s.last_prompt_eval_ms), s.last_decode_tokens,
             static_cast<long long>(s.last_decode_ms), s.active_kv_type.c_str());
        if (exit_code != STATUS_OK) return exit_code;
        if (output_corrupt) {
            s.set_last_error("Trailing malformed UTF-8 was replaced with U+FFFD");
            return STATUS_OUTPUT_CORRUPT;
        }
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

} // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeInit(JNIEnv *, jobject) {
    auto &s = state();
    std::lock_guard<std::mutex> lock(s.mutex);
    if (!s.backend_initialized.load()) {
        llama_log_set(elvyn_llama_log_callback, nullptr);
        llama_backend_init();
        s.backend_initialized.store(true);
        LOGI("ELVYN llama backend initialized (ABI=%s, KleidiAI=%d)", ELVYN_ANDROID_ABI, GGML_CPU_KLEIDIAI);
    }
}

JNIEXPORT jboolean JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeIsModelLoaded(JNIEnv *, jobject) {
    auto &s = state();
    std::lock_guard<std::mutex> lock(s.mutex);
    return (s.model != nullptr && s.ctx != nullptr) ? JNI_TRUE : JNI_FALSE;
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
        << "\"kleidiAiEnabled\":" << (GGML_CPU_KLEIDIAI ? "true" : "false")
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
        jint flash_attn_mode
) {
    if (!jpath) return STATUS_INVALID_ARG;
    auto &s = state();
    std::lock_guard<std::mutex> lock(s.mutex);
    s.clear_last_error();

    try {
        if (!s.backend_initialized.load()) {
            llama_log_set(elvyn_llama_log_callback, nullptr);
            llama_backend_init();
            s.backend_initialized.store(true);
            LOGI("ELVYN llama backend initialized (ABI=%s, KleidiAI=%d)", ELVYN_ANDROID_ABI, GGML_CPU_KLEIDIAI);
        }

        // Always release previous model/context BEFORE allocating the next (prevents double-peak RAM).
        s.release_model_locked();
        s.abort_requested.store(false);

        std::string path_str = jstring_to_utf8_safe(env, jpath);
        if (path_str.empty()) {
            s.set_last_error("Model path decoded empty");
            return STATUS_INVALID_ARG;
        }

        const auto t0 = std::chrono::steady_clock::now();

        llama_model_params mparams = llama_model_default_params();
        mparams.n_gpu_layers = 0; // CPU backend baseline; Vulkan disabled pending device benchmark.
        mparams.load_mode = (use_mmap == JNI_TRUE) ? LLAMA_LOAD_MODE_MMAP : LLAMA_LOAD_MODE_NONE; // Never blind mlock on mobile.

        llama_model *model = llama_model_load_from_file(path_str.c_str(), mparams);
        if (!model) {
            LOGE("llama_model_load_from_file failed for selected GGUF");
            s.set_last_error("llama_model_load_from_file returned null (corrupt GGUF or unsupported quantization/architecture)");
            return STATUS_LOAD_FAILED;
        }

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
            llama_model_free(model);
            LOGE("llama_init_from_model failed");
            s.set_last_error("Failed to allocate llama_context (insufficient RAM or incompatible context parameters)");
            return STATUS_CONTEXT_FAILED;
        }

        llama_set_abort_callback(ctx, abort_callback, &s.abort_requested);

        s.model = model;
        s.ctx = ctx;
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
        s.cached_tokens.clear();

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
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeRequestCancel(JNIEnv *, jobject) {
    state().abort_requested.store(true, std::memory_order_relaxed);
}

JNIEXPORT jint JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeGenerate(
        JNIEnv *env,
        jobject,
        jstring jsystem_prompt,
        jstring juser_prompt,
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
    if (!juser_prompt || !callback) return STATUS_INVALID_ARG;
    std::vector<common_chat_msg> msgs;
    const std::string sys = jstring_to_utf8_safe(env, jsystem_prompt);
    const std::string usr = jstring_to_utf8_safe(env, juser_prompt);
    if (!sys.empty()) {
        common_chat_msg m;
        m.role = "system";
        m.content = sys;
        msgs.push_back(std::move(m));
    }
    common_chat_msg u;
    u.role = "user";
    u.content = usr;
    msgs.push_back(std::move(u));
    return generate_internal(env, msgs, max_new_tokens, timeout_millis, temperature, top_p, top_k, repeat_penalty, seed, enable_thinking, enable_prefix_cache, callback);
}

JNIEXPORT jint JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeGenerateMessages(
        JNIEnv *env,
        jobject,
        jobjectArray jroles,
        jobjectArray jcontents,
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
    if (!jroles || !jcontents || !callback) return STATUS_INVALID_ARG;
    const jsize n_roles = env->GetArrayLength(jroles);
    const jsize n_contents = env->GetArrayLength(jcontents);
    if (n_roles <= 0 || n_roles != n_contents) return STATUS_INVALID_ARG;

    std::vector<common_chat_msg> msgs;
    msgs.reserve(static_cast<size_t>(n_roles));
    for (jsize i = 0; i < n_roles; ++i) {
        auto jrole = static_cast<jstring>(env->GetObjectArrayElement(jroles, i));
        auto jcontent = static_cast<jstring>(env->GetObjectArrayElement(jcontents, i));
        common_chat_msg m;
        m.role = jstring_to_utf8_safe(env, jrole);
        m.content = jstring_to_utf8_safe(env, jcontent);
        if (jrole) env->DeleteLocalRef(jrole);
        if (jcontent) env->DeleteLocalRef(jcontent);
        if (m.role.empty()) m.role = "user";
        msgs.push_back(std::move(m));
    }
    return generate_internal(env, msgs, max_new_tokens, timeout_millis, temperature, top_p, top_k, repeat_penalty, seed, enable_thinking, enable_prefix_cache, callback);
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
    s.abort_requested.store(true, std::memory_order_relaxed);
    std::lock_guard<std::mutex> lock(s.mutex);
    s.release_model_locked();
    LOGI("Unloaded model and freed native context");
}

JNIEXPORT void JNICALL
Java_com_elvyn_core_inference_LlamaNativeBridge_nativeShutdown(JNIEnv *, jobject) {
    auto &s = state();
    s.abort_requested.store(true, std::memory_order_relaxed);
    std::lock_guard<std::mutex> lock(s.mutex);
    s.release_model_locked();
    if (s.backend_initialized.load()) {
        llama_backend_free();
        s.backend_initialized.store(false);
    }
}

} // extern "C"
