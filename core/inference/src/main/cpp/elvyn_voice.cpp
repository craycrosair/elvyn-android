// The four networks of Supertonic 3 as ggml graphs. How they fit together was learned from CrispASR's port
// (src/supertonic_tts.cpp and src/core/cpu_convnext.h) and Supertone's own example, both under the MIT licence;
// their notices are in app/src/main/assets/licenses.
#include "elvyn_voice.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <functional>
#include <map>
#include <random>
#include <stdexcept>

#include "ggml-alloc.h"
#include "ggml-backend.h"
#include "ggml-cpp.h"
#include "ggml-impl.h"
#include "ggml.h"
#include "gguf.h"

namespace elvyn {
namespace {

using T = ggml_tensor;

constexpr int64_t kStyleTokens = 50;
constexpr int64_t kLatent = 144;  // 24 channels of 6 short frames each
constexpr int32_t kShort = 6;     // short frames in a latent one
constexpr int32_t kHop = 512;     // samples in a short frame
constexpr int32_t kWindow = 4;    // how far the text's attention knows the distance
constexpr int64_t kAngles = 32;
constexpr size_t kNodes = 4096;
constexpr float kLongest = 60.0f; // seconds in one go. A sentence takes a few.

// ---- What ggml lacks, or does in a slow way. Rows are moments in time, with all channels of a moment together. ----

void share(int64_t n, int ith, int nth, int64_t &begin, int64_t &end) {
    begin = n * ith / nth;
    end = n * (ith + 1) / nth;
}

const float *row(const T *t, int64_t i) { return reinterpret_cast<const float *>(static_cast<const char *>(t->data) + i * t->nb[1]); }
float *row(T *t, int64_t i) { return reinterpret_cast<float *>(static_cast<char *>(t->data) + i * t->nb[1]); }

struct Reach { int32_t dilation; int32_t left; };
void *packed(Reach r) { return reinterpret_cast<void *>(static_cast<intptr_t>(r.left) << 8 | r.dilation); }
Reach unpacked(void *p) { const auto v = reinterpret_cast<intptr_t>(p); return {static_cast<int32_t>(v & 0xff), static_cast<int32_t>(v >> 8)}; }

// Each channel with its own small filter. Beyond both ends the outermost moment counts on.
void own_filters_op(T *dst, const T *x, const T *kernel, const T *bias, int ith, int nth, void *data) {
    const int64_t channels = x->ne[0], frames = x->ne[1], taps = kernel->ne[0];
    const Reach reach = unpacked(data);
    const auto *k = static_cast<const float *>(kernel->data);
    const auto *b = static_cast<const float *>(bias->data);
    std::vector<float> by_tap(static_cast<size_t>(taps * channels));
    for (int64_t c = 0; c < channels; ++c) for (int64_t i = 0; i < taps; ++i) by_tap[i * channels + c] = k[c * taps + i];
    int64_t begin, end;
    share(frames, ith, nth, begin, end);
    for (int64_t t = begin; t < end; ++t) {
        float *__restrict out = row(dst, t);
        std::copy(b, b + channels, out);
        for (int64_t i = 0; i < taps; ++i) {
            const float *__restrict in = row(x, std::clamp<int64_t>(t - reach.left + i * reach.dilation, 0, frames - 1));
            const float *__restrict w = by_tap.data() + i * channels;
            for (int64_t c = 0; c < channels; ++c) out[c] += w[c] * in[c];
        }
    }
}

// Puts each moment and the ones before it side by side, so that a plain matrix can act as a filter over them.
void unfold_op(T *dst, const T *x, int ith, int nth, void *data) {
    const int64_t channels = x->ne[0], frames = x->ne[1], taps = unpacked(data).left + 1;
    int64_t begin, end;
    share(frames, ith, nth, begin, end);
    for (int64_t t = begin; t < end; ++t) {
        float *out = row(dst, t);
        for (int64_t i = 0; i < taps; ++i) {
            const float *in = row(x, std::max<int64_t>(0, t - (taps - 1) + i));
            for (int64_t c = 0; c < channels; ++c) out[c * taps + i] = in[c];
        }
    }
}

// GELU by the error function, as the model was trained with. ggml's own takes one number at a time.
void gelu_op(T *dst, const T *x, int ith, int nth, void *) {
    int64_t begin, end;
    share(x->ne[1], ith, nth, begin, end);
    const int64_t n = x->ne[0];
    for (int64_t t = begin; t < end; ++t) {
        const float *__restrict in = row(x, t);
        float *__restrict out = row(dst, t);
        for (int64_t i = 0; i < n; ++i) {
            // erf(z) = z P(z^2) / Q(z^2) up to 4, where it is 1 as far as a float can tell. From CrispASR.
            const float z = std::min(std::max(in[i] * 0.70710678f, -4.0f), 4.0f);
            const float s = z * z;
            const float p = (((((-4.483993794373e-08f * s - 2.886873461765e-07f) * s + 3.057591328603e-04f) * s + 2.956004916655e-03f) * s +
                              5.093846094977e-02f) * s + 1.669030996680e-01f) * s + 1.128379168145f;
            const float q = (((((-6.200882801737e-07f * s + 4.100005926556e-05f) * s + 1.039862603067e-03f) * s + 1.349138154221e-02f) * s +
                              1.055585676590e-01f) * s + 4.812473929953e-01f) * s + 1.0f;
            out[i] = 0.5f * in[i] * (1.0f + z * p / q);
        }
    }
}

// Adds to each score how the two letters stand to each other. scores: [from, to, head], q: [size, to, head].
void nearness_op(T *dst, const T *scores, const T *q, const T *table, int ith, int nth, void *) {
    const int64_t letters = scores->ne[0], size = q->ne[0];
    const float scale = 1.0f / std::sqrt(static_cast<float>(size));
    int64_t begin, end;
    share(scores->ne[1] * scores->ne[2], ith, nth, begin, end);
    for (int64_t r = begin; r < end; ++r) {
        const int64_t i = r % letters;
        const auto *in = static_cast<const float *>(scores->data) + r * letters;
        auto *out = static_cast<float *>(dst->data) + r * letters;
        const auto *query = static_cast<const float *>(q->data) + r * size;
        std::copy(in, in + letters, out);
        for (int64_t j = std::max<int64_t>(0, i - kWindow); j < std::min(letters, i + kWindow + 1); ++j) {
            const auto *w = static_cast<const float *>(table->data) + (j - i + kWindow) * size;
            float sum = 0.0f;
            for (int64_t d = 0; d < size; ++d) sum += query[d] * w[d];
            out[j] += sum * scale;
        }
    }
}

// The same for what the scores bring along. x: [size, to, head], scores: [from, to, head].
void nearness_value_op(T *dst, const T *x, const T *scores, const T *table, int ith, int nth, void *) {
    const int64_t letters = scores->ne[0], size = x->ne[0];
    int64_t begin, end;
    share(x->ne[1] * x->ne[2], ith, nth, begin, end);
    for (int64_t r = begin; r < end; ++r) {
        const int64_t i = r % letters;
        const auto *in = static_cast<const float *>(x->data) + r * size;
        auto *out = static_cast<float *>(dst->data) + r * size;
        const auto *score = static_cast<const float *>(scores->data) + r * letters;
        std::copy(in, in + size, out);
        for (int64_t j = std::max<int64_t>(0, i - kWindow); j < std::min(letters, i + kWindow + 1); ++j) {
            const auto *w = static_cast<const float *>(table->data) + (j - i + kWindow) * size;
            for (int64_t d = 0; d < size; ++d) out[d] += score[j] * w[d];
        }
    }
}

// ---- Layers ----

struct Linear { T *w = nullptr; T *b = nullptr; };
struct Norm { T *w = nullptr; T *b = nullptr; float eps = 1e-6f; };
struct ConvNext { T *kernel = nullptr, *bias = nullptr, *gamma = nullptr; Norm norm; Linear up, down; int32_t dilation = 1; };
struct TextLayer { Linear q, k, v, o, up, down; T *near_k = nullptr, *near_v = nullptr; Norm first, second; };
struct Attention { Linear q, k, v, o; };
struct FlowBlock { std::array<ConvNext, 6> conv; Linear time; Attention text, style; Norm text_norm, style_norm; };

T *apply(ggml_context *g, const Linear &l, T *x) {
    x = ggml_mul_mat(g, l.w, x);
    return l.b != nullptr ? ggml_add(g, x, l.b) : x;
}

T *apply(ggml_context *g, const Norm &n, T *x) { return ggml_add(g, ggml_mul(g, ggml_norm(g, x, n.eps), n.w), n.b); }

T *apply(ggml_context *g, const ConvNext &c, T *x, bool past_only) {
    const auto taps = static_cast<int32_t>(c.kernel->ne[0]);
    const int32_t left = (past_only ? taps - 1 : taps / 2) * c.dilation;
    T *y = ggml_map_custom3(g, x, c.kernel, c.bias, own_filters_op, GGML_N_TASKS_MAX, packed({c.dilation, left}));
    y = apply(g, c.up, apply(g, c.norm, y));
    y = apply(g, c.down, ggml_map_custom1(g, y, gelu_op, GGML_N_TASKS_MAX, nullptr));
    return ggml_add(g, x, ggml_mul(g, y, c.gamma));
}

T *heads(ggml_context *g, T *x, int64_t count) { // [size * count, n] to [size, n, count]
    return ggml_cont(g, ggml_permute(g, ggml_reshape_3d(g, x, x->ne[0] / count, count, x->ne[1]), 0, 2, 1, 3));
}

T *joined(ggml_context *g, T *x) { // and back
    return ggml_reshape_2d(g, ggml_cont(g, ggml_permute(g, x, 0, 2, 1, 3)), x->ne[0] * x->ne[2], x->ne[1]);
}

T *mixed(ggml_context *g, T *v, T *scores) { // what the scores pick out of v: [size, from, head]
    return ggml_mul_mat(g, ggml_cont(g, ggml_permute(g, v, 1, 0, 2, 3)), scores);
}

T *apply(ggml_context *g, const TextLayer &l, T *x, int64_t count) {
    T *q = heads(g, apply(g, l.q, x), count);
    T *scores = ggml_mul_mat(g, heads(g, apply(g, l.k, x), count), q);
    scores = ggml_scale(g, scores, 1.0f / std::sqrt(static_cast<float>(q->ne[0])));
    scores = ggml_soft_max(g, ggml_map_custom3(g, scores, q, l.near_k, nearness_op, GGML_N_TASKS_MAX, nullptr));
    T *y = mixed(g, heads(g, apply(g, l.v, x), count), scores);
    y = ggml_map_custom3(g, y, scores, l.near_v, nearness_value_op, GGML_N_TASKS_MAX, nullptr);
    x = apply(g, l.first, ggml_add(g, x, apply(g, l.o, joined(g, y))));
    return apply(g, l.second, ggml_add(g, x, apply(g, l.down, ggml_relu(g, apply(g, l.up, x)))));
}

T *style_attention(ggml_context *g, const Attention &a, T *x, T *keys, T *values, float scale) {
    T *q = heads(g, apply(g, a.q, x), 2);
    T *k = heads(g, ggml_tanh(g, apply(g, a.k, keys)), 2);
    T *scores = ggml_soft_max(g, ggml_scale(g, ggml_mul_mat(g, k, q), 1.0f / scale));
    return apply(g, a.o, joined(g, mixed(g, heads(g, apply(g, a.v, values), 2), scores)));
}

struct Angles { T *cos; T *sin; };

T *turned(ggml_context *g, T *x, const Angles &a) { // x: [64, n, head]
    const int64_t half = x->ne[0] / 2;
    T *one = ggml_cont(g, ggml_view_3d(g, x, half, x->ne[1], x->ne[2], x->nb[1], x->nb[2], 0));
    T *two = ggml_cont(g, ggml_view_3d(g, x, half, x->ne[1], x->ne[2], x->nb[1], x->nb[2], half * x->nb[0]));
    return ggml_concat(g, ggml_sub(g, ggml_mul(g, one, a.cos), ggml_mul(g, two, a.sin)),
                       ggml_add(g, ggml_mul(g, one, a.sin), ggml_mul(g, two, a.cos)), 0);
}

std::vector<uint32_t> code_points(const std::string &text) {
    std::vector<uint32_t> out;
    for (size_t i = 0; i < text.size();) {
        const auto lead = static_cast<unsigned char>(text[i]);
        const size_t length = lead < 0x80 ? 1 : lead >> 5 == 0x6 ? 2 : lead >> 4 == 0xe ? 3 : lead >> 3 == 0x1e ? 4 : 0;
        if (length == 0 || i + length > text.size()) { ++i; continue; }
        uint32_t c = length == 1 ? lead : lead & (0x7f >> length);
        for (size_t k = 1; k < length; ++k) c = c << 6 | (static_cast<unsigned char>(text[i + k]) & 0x3f);
        out.push_back(c);
        i += length;
    }
    return out;
}

struct FileCloser { void operator()(FILE *f) const { std::fclose(f); } };

} // namespace

struct VoiceModel::Parts {
    ggml_backend_ptr cpu;
    ggml_context_ptr plain, fast; // tensors as ggml reads them, and those in the order that its fastest routines want
    ggml_backend_buffer_ptr plain_memory, fast_memory;
    std::map<std::string, T *> tensors;

    int32_t rate = 44100;
    float guide = 4.0f, unguide = 3.0f, latent_scale = 0.25f;
    float text_scale = 16.0f, style_scale = 16.0f, encoder_scale = 16.0f;
    std::vector<int32_t> letters; // the model's number for each character, or -1
    std::vector<float> angles, time_rates;
    struct Style { std::vector<float> sound, length; };
    std::map<std::string, Style> styles;

    // How long it takes to say
    T *length_letters = nullptr, *length_token = nullptr, *length_slope = nullptr;
    std::array<ConvNext, 6> length_conv;
    std::array<TextLayer, 2> length_text;
    Linear length_out, length_first, length_second;
    // What the letters mean for the sound
    T *text_letters = nullptr, *style_keys = nullptr;
    std::array<ConvNext, 6> text_conv;
    std::array<TextLayer, 4> text_layers;
    Attention prompt_one, prompt_two;
    Norm prompt_norm;
    // From noise to sound, in steps
    Linear flow_in, flow_out, time_one, time_two;
    std::array<FlowBlock, 4> flow;
    std::array<ConvNext, 4> flow_last;
    T *free_text = nullptr, *free_keys = nullptr, *free_values = nullptr;
    // From there to samples
    Linear sound_in, sound_mid, sound_out;
    std::array<ConvNext, 10> sound_conv;
    T *sound_scale = nullptr, *sound_shift = nullptr, *latent_mean = nullptr, *latent_std = nullptr;
    float sound_slope = 0.25f;

    template <typename... Size>
    T *get(const std::string &name, Size... size) const {
        const auto it = tensors.find(name);
        if (it == tensors.end()) throw std::runtime_error("no " + name);
        const std::array<int64_t, sizeof...(size)> want{static_cast<int64_t>(size)...};
        for (size_t i = 0; i < want.size(); ++i)
            if (want[i] != 0 && it->second->ne[i] != want[i]) throw std::runtime_error(name + " has another size");
        return it->second;
    }

    std::vector<float> floats(const std::string &name) const {
        const T *t = get(name);
        std::vector<float> out(static_cast<size_t>(ggml_nelements(t)));
        if (t->type != GGML_TYPE_F32) throw std::runtime_error(name + " is of another type");
        ggml_backend_tensor_get(t, out.data(), 0, ggml_nbytes(t));
        return out;
    }

    Linear linear(const std::string &name, int64_t in, int64_t out, bool bias = true) const {
        return {get(name + ".weight", in, out), bias ? get(name + ".bias", out) : nullptr};
    }
    Norm norm(const std::string &name, int64_t size, float eps) const { return {get(name + ".weight", size), get(name + ".bias", size), eps}; }
    ConvNext conv_next(const std::string &name, int64_t size, int64_t inner, int32_t dilation, const char *filter = ".dwconv") const {
        ConvNext c;
        c.kernel = get(name + filter + ".weight", 0, 1, size);
        c.bias = get(name + filter + ".bias", size);
        c.gamma = get(name + ".gamma", size);
        c.norm = norm(name + ".norm.norm", size, 1e-6f);
        c.up = linear(name + ".pwconv1", size, inner);
        c.down = linear(name + ".pwconv2", inner, size);
        c.dilation = dilation;
        return c;
    }
    TextLayer text_layer(const std::string &name, int32_t i, int64_t size, int64_t inner, int64_t head) const {
        const std::string n = std::to_string(i), a = name + ".attn_layers." + n, f = name + ".ffn_layers." + n;
        return {linear(a + ".conv_q", size, size), linear(a + ".conv_k", size, size), linear(a + ".conv_v", size, size),
                linear(a + ".conv_o", size, size), linear(f + ".conv_1", size, inner), linear(f + ".conv_2", inner, size),
                get(a + ".emb_rel_k", head, 2 * kWindow + 1), get(a + ".emb_rel_v", head, 2 * kWindow + 1),
                norm(name + ".norm_layers_1." + n + ".norm", size, 1e-5f), norm(name + ".norm_layers_2." + n + ".norm", size, 1e-5f)};
    }
    Attention attention(const std::string &name, int64_t in, int64_t side, int64_t inner, int64_t out) const {
        return {linear(name + ".W_query.linear", in, inner), linear(name + ".W_key.linear", side, inner),
                linear(name + ".W_value.linear", side, inner), linear(name + ".out_fc.linear", inner, out)};
    }

    void read(const std::string &path);
    void bind();
    bool run(size_t nodes, const std::function<T *(ggml_context *)> &build, const std::function<void(int32_t)> &feed,
             std::vector<float> &out, int32_t times, const std::function<bool()> &go_on);
    T *half(ggml_context *g, T *x, T *time, T *text, T *keys, T *values, const Angles &here, const Angles &there) const;
};

namespace {

// Where a matrix is best kept: ggml has routines for this processor that want it in an order of their own.
ggml_backend_buffer_type_t best_place(ggml_backend_dev_t device, ggml_type type, int64_t in, int64_t out) {
    const auto extras = reinterpret_cast<ggml_backend_dev_get_extra_bufts_t>(
            ggml_backend_reg_get_proc_address(ggml_backend_dev_backend_reg(device), "ggml_backend_dev_get_extra_bufts"));
    if (extras == nullptr) return nullptr;
    for (ggml_backend_buffer_type_t *place = extras(device); place != nullptr && *place != nullptr; ++place) {
        ggml_context_ptr g(ggml_init({4 * ggml_tensor_overhead(), nullptr, true}));
        T *w = ggml_new_tensor_2d(g.get(), type, in, out);
        T *op = ggml_mul_mat(g.get(), w, ggml_new_tensor_2d(g.get(), GGML_TYPE_F32, in, 512));
        ggml_backend_buffer_ptr nothing(ggml_backend_buft_alloc_buffer(*place, 0));
        w->buffer = nothing.get();
        const bool can = ggml_backend_dev_supports_op(device, op);
        w->buffer = nullptr;
        if (can) return *place;
    }
    return nullptr;
}

} // namespace

void VoiceModel::Parts::read(const std::string &path) {
    ggml_context *listed = nullptr;
    gguf_context_ptr file(gguf_init_from_file(path.c_str(), {/*no_alloc=*/true, &listed}));
    ggml_context_ptr list(listed);
    if (!file) throw std::runtime_error("not a GGUF file");
    const auto key = [&](const char *name) { return gguf_find_key(file.get(), name); };
    if (const int64_t k = key("general.architecture"); k < 0 || gguf_get_kv_type(file.get(), k) != GGUF_TYPE_STRING ||
            std::strcmp(gguf_get_val_str(file.get(), k), "supertonic-tts") != 0) throw std::runtime_error("not a voice");
    const auto number = [&](const char *name, float &into) {
        const int64_t k = key(name);
        if (k >= 0 && gguf_get_kv_type(file.get(), k) == GGUF_TYPE_FLOAT32) into = gguf_get_val_f32(file.get(), k);
    };
    number("supertonic.vf.cfg_cond", guide);
    number("supertonic.vf.cfg_uncond", unguide);
    number("supertonic.vf.normalizer_scale", latent_scale);
    number("supertonic.vf.text_attn_scale", text_scale);
    number("supertonic.vf.style_attn_scale", style_scale);
    number("supertonic.te.spte_attn_scale", encoder_scale);
    if (const int64_t k = key("supertonic.sample_rate"); k >= 0 && gguf_get_kv_type(file.get(), k) == GGUF_TYPE_UINT32)
        rate = static_cast<int32_t>(gguf_get_val_u32(file.get(), k));

    cpu.reset(ggml_backend_init_by_type(GGML_BACKEND_DEVICE_TYPE_CPU, nullptr));
    if (!cpu) throw std::runtime_error("no processor");
    const ggml_backend_dev_t device = ggml_backend_get_device(cpu.get());
    const ggml_backend_buffer_type_t place = best_place(device, GGML_TYPE_Q8_0, 512, 2048);

    const int64_t count = gguf_get_n_tensors(file.get());
    const ggml_init_params room{static_cast<size_t>(count + 1) * ggml_tensor_overhead(), nullptr, true};
    plain.reset(ggml_init(room));
    fast.reset(ggml_init(room));
    for (int64_t i = 0; i < count; ++i) {
        const std::string name = gguf_get_tensor_name(file.get(), i);
        if (name.rfind("text.nfkd", 0) == 0 || name.rfind("text.ccc", 0) == 0) continue; // Android can do that
        const T *from = ggml_get_tensor(list.get(), name.c_str());
        std::array<int64_t, 4> size{from->ne[0], from->ne[1], from->ne[2], from->ne[3]};
        if (size[0] == 1) size = {size[1], size[2], size[3], 1}; // a list of channels
        // A filter over all channels, used as a matrix. See unfold_op.
        if (name == "voc.embed.net.weight" || name == "voc.head.layer1.net.weight") size = {size[0] * size[1], size[2], 1, 1};
        const bool matrix = size[1] > 1 && size[2] == 1 && from->type == GGML_TYPE_F16 && name.find("char_embedder") == std::string::npos;
        const bool small = matrix && size[0] % ggml_blck_size(GGML_TYPE_Q8_0) == 0;
        const ggml_type type = small ? GGML_TYPE_Q8_0 : matrix ? GGML_TYPE_F32 : from->type;
        const bool special = small && place != nullptr && best_place(device, type, size[0], size[1]) == place;
        T *t = ggml_new_tensor(special ? fast.get() : plain.get(), type, 4, size.data());
        ggml_set_name(t, name.c_str());
        tensors[name] = t;
    }
    plain_memory.reset(ggml_backend_alloc_ctx_tensors(plain.get(), cpu.get()));
    if (place != nullptr && ggml_get_first_tensor(fast.get()) != nullptr) {
        fast_memory.reset(ggml_backend_alloc_ctx_tensors_from_buft(fast.get(), place));
        if (!fast_memory) throw std::runtime_error("no memory");
    }
    if (!plain_memory) throw std::runtime_error("no memory");

    const std::unique_ptr<FILE, FileCloser> bytes(std::fopen(path.c_str(), "rb"));
    if (!bytes) throw std::runtime_error("cannot be opened");
    std::vector<char> raw, made;
    std::vector<float> wide;
    for (int64_t i = 0; i < count; ++i) {
        const auto it = tensors.find(gguf_get_tensor_name(file.get(), i));
        if (it == tensors.end()) continue;
        T *t = it->second;
        raw.resize(gguf_get_tensor_size(file.get(), i));
        if (fseeko(bytes.get(), static_cast<off_t>(gguf_get_data_offset(file.get()) + gguf_get_tensor_offset(file.get(), i)), SEEK_SET) != 0 ||
            std::fread(raw.data(), 1, raw.size(), bytes.get()) != raw.size()) throw std::runtime_error("ends too soon");
        if (gguf_get_tensor_type(file.get(), i) == t->type) {
            ggml_backend_tensor_set(t, raw.data(), 0, ggml_nbytes(t));
            continue;
        }
        wide.resize(static_cast<size_t>(ggml_nelements(t)));
        ggml_fp16_to_fp32_row(reinterpret_cast<const ggml_fp16_t *>(raw.data()), wide.data(), ggml_nelements(t));
        if (t->type == GGML_TYPE_F32) {
            ggml_backend_tensor_set(t, wide.data(), 0, ggml_nbytes(t));
        } else {
            made.resize(ggml_nbytes(t));
            ggml_quantize_chunk(t->type, wide.data(), made.data(), 0, t->ne[1], t->ne[0], nullptr);
            ggml_backend_tensor_set(t, made.data(), 0, made.size());
        }
    }
}

void VoiceModel::Parts::bind() {
    const T *table = get("text.unicode_indexer", 65536);
    if (table->type != GGML_TYPE_I32) throw std::runtime_error("the letters are of another type");
    letters.resize(65536);
    ggml_backend_tensor_get(table, letters.data(), 0, letters.size() * sizeof(int32_t));

    for (const auto &[name, t] : tensors) {
        if (name.rfind("voice.", 0) != 0 || name.size() < 10 || name.substr(name.size() - 4) != ".ttl") continue;
        const std::string voice = name.substr(6, name.size() - 10);
        get(name, 256, kStyleTokens);
        get("voice." + voice + ".dp", 16, 8);
        styles[voice] = {floats(name), floats("voice." + voice + ".dp")};
    }
    if (styles.empty()) throw std::runtime_error("no voices");

    const std::string length = "dp.sentence_encoder.";
    length_letters = get(length + "text_embedder.char_embedder.weight", 64, 0);
    length_token = get(length + "sentence_token", 64);
    for (int32_t i = 0; i < 6; ++i) length_conv[i] = conv_next(length + "convnext.convnext." + std::to_string(i), 64, 256, 1);
    for (int32_t i = 0; i < 2; ++i) length_text[i] = text_layer(length + "attn_encoder", i, 64, 256, 32);
    length_out = linear(length + "proj_out.net", 64, 64, false);
    length_first = linear("dp.predictor.layers.0", 192, 128);
    length_second = linear("dp.predictor.layers.1", 128, 1);
    length_slope = get("dp.predictor.activation.weight", 1);

    constexpr std::array<int32_t, 6> text_reach{1, 1, 2, 2, 4, 4};
    text_letters = get("te.text_embedder.char_embedder.weight", 256, length_letters->ne[1]);
    style_keys = get("te.style_key", 256, kStyleTokens);
    for (int32_t i = 0; i < 6; ++i) text_conv[i] = conv_next("te.convnext.convnext." + std::to_string(i), 256, 1024, text_reach[i]);
    for (int32_t i = 0; i < 4; ++i) text_layers[i] = text_layer("te.attn_encoder", i, 256, 1024, 64);
    prompt_one = attention("te.spte.attention1", 256, 256, 256, 256);
    prompt_two = attention("te.spte.attention2", 256, 256, 256, 256);
    prompt_norm = norm("te.spte.norm.norm", 256, 1e-5f);

    constexpr std::array<int32_t, 4> flow_reach{1, 2, 4, 8};
    flow_in = {get("vf.proj_in.net.weight", kLatent, 512), nullptr};
    flow_out = {get("vf.proj_out.net.weight", 512, kLatent), nullptr};
    for (int32_t b = 0; b < 4; ++b) {
        const auto part = [&](int32_t i) { return "vf.main_blocks." + std::to_string(b * 6 + i); };
        for (int32_t i = 0; i < 4; ++i) flow[b].conv[i] = conv_next(part(0) + ".convnext." + std::to_string(i), 512, 2048, flow_reach[i]);
        flow[b].conv[4] = conv_next(part(2) + ".convnext.0", 512, 2048, 1);
        flow[b].conv[5] = conv_next(part(4) + ".convnext.0", 512, 2048, 1);
        flow[b].time = linear(part(1) + ".linear.linear", 64, 512);
        flow[b].text = attention(part(3) + ".attn", 512, 256, 512, 512);
        flow[b].text_norm = norm(part(3) + ".norm.norm", 512, 1e-6f);
        flow[b].style = attention(part(5) + ".attention", 512, 256, 256, 512);
        flow[b].style_norm = norm(part(5) + ".norm.norm", 512, 1e-6f);
    }
    for (int32_t i = 0; i < 4; ++i) flow_last[i] = conv_next("vf.last_convnext.convnext." + std::to_string(i), 512, 2048, 1);
    time_one = linear("vf.time_encoder.mlp.0.linear", 64, 256);
    time_two = linear("vf.time_encoder.mlp.2.linear", 256, 64);
    time_rates = floats("vf.time_freqs");
    angles = floats("vf.rotary_theta");
    if (time_rates.size() != kAngles || angles.size() != kAngles) throw std::runtime_error("the angles have another size");
    free_text = get("vf.uncond.text", 256);
    free_keys = get("vf.uncond.style_key", 256, kStyleTokens);
    free_values = get("vf.uncond.style_value", 256, kStyleTokens);

    constexpr std::array<int32_t, 10> sound_reach{1, 2, 4, 1, 2, 4, 1, 1, 1, 1};
    sound_in = linear("voc.embed.net", 7 * 24, 512);
    for (int32_t i = 0; i < 10; ++i) sound_conv[i] = conv_next("voc.convnext." + std::to_string(i), 512, 2048, sound_reach[i], ".dwconv.net");
    sound_mid = linear("voc.head.layer1.net", 3 * 512, 2048);
    sound_out = {get("voc.head.layer2.weight", 2048, kHop), nullptr};
    sound_slope = floats("voc.head.act.weight").at(0);
    latent_mean = get("voc.latent_mean", 24);
    latent_std = get("voc.latent_std", 24);
    // The last norm always does the same, so it becomes one factor and one summand for each channel.
    sound_scale = get("voc.final_norm.norm.weight", 512);
    sound_shift = get("voc.final_norm.norm.bias", 512);
    std::vector<float> scale = floats("voc.final_norm.norm.weight"), shift = floats("voc.final_norm.norm.bias");
    const std::vector<float> mean = floats("voc.final_norm.norm.running_mean"), spread = floats("voc.final_norm.norm.running_var");
    if (mean.size() != 512 || spread.size() != 512) throw std::runtime_error("the last norm has another size");
    for (size_t i = 0; i < scale.size(); ++i) {
        scale[i] /= std::sqrt(spread[i] + 1e-5f);
        shift[i] -= mean[i] * scale[i];
    }
    ggml_backend_tensor_set(sound_scale, scale.data(), 0, scale.size() * sizeof(float));
    ggml_backend_tensor_set(sound_shift, shift.data(), 0, shift.size() * sizeof(float));
}

// Builds a graph and runs it `times` times. `feed` sets the inputs before each run, because ggml writes over them.
bool VoiceModel::Parts::run(size_t nodes, const std::function<T *(ggml_context *)> &build, const std::function<void(int32_t)> &feed,
                            std::vector<float> &out, int32_t times, const std::function<bool()> &go_on) {
    ggml_context_ptr g(ggml_init({nodes * ggml_tensor_overhead() + ggml_graph_overhead_custom(nodes, false), nullptr, true}));
    T *result = build(g.get());
    ggml_set_output(result);
    ggml_cgraph *graph = ggml_new_graph_custom(g.get(), nodes, false);
    ggml_build_forward_expand(graph, result);
    ggml_gallocr_ptr memory(ggml_gallocr_new(ggml_backend_get_default_buffer_type(cpu.get())));
    if (!ggml_gallocr_alloc_graph(memory.get(), graph)) throw std::runtime_error("no memory");
    out.resize(static_cast<size_t>(ggml_nelements(result)));
    for (int32_t i = 0; i < times; ++i) {
        feed(i);
        if (!go_on() || ggml_backend_graph_compute(cpu.get(), graph) != GGML_STATUS_SUCCESS) return false;
        ggml_backend_tensor_get(result, out.data(), 0, ggml_nbytes(result));
    }
    return true;
}

// Where the sound should move, given a text and a voice. x: [144, moments].
T *VoiceModel::Parts::half(ggml_context *g, T *x, T *time, T *text, T *keys, T *values, const Angles &here, const Angles &there) const {
    x = apply(g, flow_in, x);
    for (const FlowBlock &b : flow) {
        for (int32_t i = 0; i < 4; ++i) x = apply(g, b.conv[i], x, false);
        x = apply(g, b.conv[4], ggml_add(g, x, apply(g, b.time, time)), false);
        T *q = turned(g, heads(g, apply(g, b.text.q, x), 8), here);
        T *k = turned(g, heads(g, apply(g, b.text.k, text), 8), there);
        T *scores = ggml_soft_max(g, ggml_scale(g, ggml_mul_mat(g, k, q), 1.0f / text_scale));
        T *said = apply(g, b.text.o, joined(g, mixed(g, heads(g, apply(g, b.text.v, text), 8), scores)));
        x = apply(g, b.conv[5], apply(g, b.text_norm, ggml_add(g, x, said)), false);
        x = apply(g, b.style_norm, ggml_add(g, x, style_attention(g, b.style, x, keys, values, style_scale)));
    }
    for (const ConvNext &c : flow_last) x = apply(g, c, x, false);
    return apply(g, flow_out, x);
}

VoiceModel::VoiceModel() = default;
VoiceModel::~VoiceModel() = default;

int32_t VoiceModel::sample_rate() const { return parts_ ? parts_->rate : 0; }

bool VoiceModel::load(const std::string &path, int32_t threads) {
    parts_.reset();
    try {
        auto parts = std::make_unique<Parts>();
        parts->read(path);
        parts->bind();
        const ggml_backend_reg_t reg = ggml_backend_dev_backend_reg(ggml_backend_get_device(parts->cpu.get()));
        if (const auto set = reinterpret_cast<ggml_backend_set_n_threads_t>(ggml_backend_reg_get_proc_address(reg, "ggml_backend_set_n_threads")))
            set(parts->cpu.get(), threads);
        if (const auto set = reinterpret_cast<ggml_backend_set_abort_callback_t>(ggml_backend_reg_get_proc_address(reg, "ggml_backend_set_abort_callback")))
            set(parts->cpu.get(), [](void *stopped) { return static_cast<std::atomic<bool> *>(stopped)->load(std::memory_order_relaxed); }, &stopped_);
        parts_ = std::move(parts);
        return true;
    } catch (const std::exception &e) {
        GGML_LOG_ERROR("The voice does not load: %s\n", e.what());
        return false;
    }
}

std::vector<float> VoiceModel::say(const std::string &text, const How &how) {
    if (!parts_) return {};
    Parts &p = *parts_;
    const auto style = p.styles.find(how.voice);
    if (style == p.styles.end() || how.steps < 1 || !(how.speed > 0.0f)) return {};
    const auto going = [&] { return !stopped_.load(std::memory_order_relaxed); };

    // The language stands around the text as a mark. Only here: in the text itself it is taken out by NaturalText.kt.
    std::vector<int32_t> ids;
    const auto known = static_cast<int32_t>(p.text_letters->ne[1]);
    for (const uint32_t c : code_points("<" + how.language + ">" + text + "</" + how.language + ">")) {
        const int32_t id = c < p.letters.size() ? p.letters[c] : -1;
        if (id >= 0 && id < known) ids.push_back(id); // what the model has no sound for is left out
    }
    const auto n = static_cast<int64_t>(ids.size());
    const auto input = [](ggml_context *g, ggml_type type, int64_t a, int64_t b) {
        T *t = ggml_new_tensor_2d(g, type, a, b);
        ggml_set_input(t);
        return t;
    };
    const auto set = [](T *t, const void *data) { ggml_backend_tensor_set(t, data, 0, ggml_nbytes(t)); };

    try {
        T *in = nullptr, *voice = nullptr;
        std::vector<float> seconds;
        if (!p.run(1024, [&](ggml_context *g) {
                in = input(g, GGML_TYPE_I32, n, 1);
                voice = input(g, GGML_TYPE_F32, 128, 1);
                T *x = ggml_concat(g, ggml_reshape_2d(g, p.length_token, 64, 1), ggml_get_rows(g, p.length_letters, in), 1);
                for (const ConvNext &c : p.length_conv) x = apply(g, c, x, false);
                T *y = x;
                for (const TextLayer &l : p.length_text) y = apply(g, l, y, 2);
                y = ggml_cont(g, ggml_view_2d(g, ggml_add(g, x, y), 64, 1, x->nb[1], 0));
                y = apply(g, p.length_first, ggml_concat(g, apply(g, p.length_out, y), voice, 0));
                // PReLU
                y = ggml_sub(g, ggml_relu(g, y), ggml_mul(g, ggml_relu(g, ggml_neg(g, y)), p.length_slope));
                return apply(g, p.length_second, y);
            }, [&](int32_t) { set(in, ids.data()); set(voice, style->second.length.data()); }, seconds, 1, going)) return {};
        const float duration = std::exp(seconds[0]) / how.speed;
        if (!(duration > 0.0f)) return {};
        const auto samples = static_cast<int64_t>(std::min(duration, kLongest) * static_cast<float>(p.rate));
        const int64_t moments = (samples + kShort * kHop - 1) / (kShort * kHop);
        if (moments < 1) return {};

        T *sound = nullptr;
        std::vector<float> meaning;
        if (!p.run(1024, [&](ggml_context *g) {
                in = input(g, GGML_TYPE_I32, n, 1);
                sound = input(g, GGML_TYPE_F32, 256, kStyleTokens);
                T *x = ggml_get_rows(g, p.text_letters, in);
                for (const ConvNext &c : p.text_conv) x = apply(g, c, x, false);
                T *y = x;
                for (const TextLayer &l : p.text_layers) y = apply(g, l, y, 4);
                x = ggml_add(g, x, y);
                y = ggml_add(g, x, style_attention(g, p.prompt_one, x, p.style_keys, sound, p.encoder_scale));
                return apply(g, p.prompt_norm, ggml_add(g, x, style_attention(g, p.prompt_two, y, p.style_keys, sound, p.encoder_scale)));
            }, [&](int32_t) { set(in, ids.data()); set(sound, style->second.sound.data()); }, meaning, 1, going)) return {};

        const auto turn = [&](int64_t count, bool cosine) {
            std::vector<float> out(static_cast<size_t>(count * kAngles));
            for (int64_t t = 0; t < count; ++t) for (int64_t i = 0; i < kAngles; ++i) {
                const float a = static_cast<float>(t) / static_cast<float>(count) * p.angles[i];
                out[t * kAngles + i] = cosine ? std::cos(a) : std::sin(a);
            }
            return out;
        };
        const std::vector<float> here_cos = turn(moments, true), here_sin = turn(moments, false);
        const std::vector<float> there_cos = turn(n, true), there_sin = turn(n, false);
        std::vector<float> x(static_cast<size_t>(moments * kLatent));
        std::mt19937 random(1); // the same noise each time, so a sentence always sounds the same
        std::normal_distribution<float> noise;
        for (float &v : x) v = noise(random);

        T *from = nullptr, *time = nullptr, *words = nullptr;
        Angles here{}, there{};
        if (!p.run(kNodes, [&](ggml_context *g) {
                from = input(g, GGML_TYPE_F32, kLatent, moments);
                time = input(g, GGML_TYPE_F32, 64, 1);
                words = input(g, GGML_TYPE_F32, 256, n);
                sound = input(g, GGML_TYPE_F32, 256, kStyleTokens);
                here = {input(g, GGML_TYPE_F32, kAngles, moments), input(g, GGML_TYPE_F32, kAngles, moments)};
                there = {input(g, GGML_TYPE_F32, kAngles, n), input(g, GGML_TYPE_F32, kAngles, n)};
                T *t = apply(g, p.time_one, time);
                t = ggml_mul(g, t, ggml_tanh(g, ggml_softplus(g, t))); // Mish
                t = apply(g, p.time_two, t);
                T *free = ggml_repeat_4d(g, p.free_text, 256, n, 1, 1);
                // Away from what the voice would say without a text, towards what it says with it.
                T *with = p.half(g, from, t, words, p.style_keys, sound, here, there);
                T *without = p.half(g, from, t, free, p.free_keys, p.free_values, here, there);
                T *move = ggml_sub(g, ggml_scale(g, with, p.guide), ggml_scale(g, without, p.unguide));
                return ggml_add(g, from, ggml_scale(g, move, 1.0f / static_cast<float>(how.steps)));
            }, [&](int32_t step) {
                std::array<float, 2 * kAngles> waves{};
                for (int64_t i = 0; i < kAngles; ++i) {
                    const float a = 1000.0f * static_cast<float>(step) / static_cast<float>(how.steps) * p.time_rates[i];
                    waves[i] = std::sin(a);
                    waves[kAngles + i] = std::cos(a);
                }
                set(from, x.data());
                set(time, waves.data());
                set(words, meaning.data());
                set(sound, style->second.sound.data());
                set(here.cos, here_cos.data());
                set(here.sin, here_sin.data());
                set(there.cos, there_cos.data());
                set(there.sin, there_sin.data());
            }, x, how.steps, going)) return {};

        std::vector<float> wave;
        if (!p.run(1024, [&](ggml_context *g) {
                from = input(g, GGML_TYPE_F32, kLatent, moments);
                T *y = ggml_reshape_3d(g, ggml_scale(g, from, 1.0f / p.latent_scale), kShort, kLatent / kShort, moments);
                y = ggml_reshape_2d(g, ggml_cont(g, ggml_permute(g, y, 1, 0, 2, 3)), kLatent / kShort, kShort * moments);
                y = ggml_add(g, ggml_mul(g, y, p.latent_std), p.latent_mean);
                const auto unfold = [&](T *t, int32_t taps) {
                    std::array<T *, 1> args{t};
                    return ggml_custom_4d(g, GGML_TYPE_F32, taps * t->ne[0], t->ne[1], 1, 1, args.data(), 1,
                                          [](T *dst, int ith, int nth, void *data) { unfold_op(dst, dst->src[0], ith, nth, data); },
                                          GGML_N_TASKS_MAX, packed({1, taps - 1}));
                };
                y = apply(g, p.sound_in, unfold(y, 7));
                for (const ConvNext &c : p.sound_conv) y = apply(g, c, y, true);
                y = ggml_add(g, ggml_mul(g, y, p.sound_scale), p.sound_shift);
                y = apply(g, p.sound_out, ggml_leaky_relu(g, apply(g, p.sound_mid, unfold(y, 3)), p.sound_slope, false));
                return ggml_reshape_1d(g, y, ggml_nelements(y));
            }, [&](int32_t) { set(from, x.data()); }, wave, 1, going)) return {};
        wave.resize(static_cast<size_t>(std::min<int64_t>(samples, static_cast<int64_t>(wave.size()))));
        return wave;
    } catch (const std::exception &e) {
        GGML_LOG_ERROR("The voice stopped: %s\n", e.what());
        return {};
    }
}

} // namespace elvyn
