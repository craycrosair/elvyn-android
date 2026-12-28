#include "elvyn_pictures.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>
#include <map>
#include <memory>
#include <random>
#include <stdexcept>

#include "common.h"
#include "elvyn_cores.h"
#include "elvyn_picture_files.h"
#include "ggml-alloc.h"
#include "ggml-backend.h"
#include "ggml-cpp.h"
#include "ggml.h"
#include "gguf.h"
#include "llama-cpp.h"
#include "llama.h"

namespace elvyn {
namespace pictures {
namespace {

using Clock = std::chrono::steady_clock;

// The model as it was trained. Its width and its number of blocks are read from the file, and every part is checked
// against them, so a wrong file is refused and never computed.
constexpr int64_t kHeadWidth = 64;
constexpr int64_t kTile = 16, kSide = kPictureSide / kTile, kTiles = kSide * kSide, kTilePoints = kTile * kTile * 3;
constexpr int64_t kTextRows = 256;  // the model always sees as many, the rest is filled up with a mark of its own
constexpr int64_t kFactRows = 20;   // rows before the text: what it says as a whole, and how to paint
constexpr int64_t kLead = kFactRows + kTextRows;
constexpr int kSteps = 4;
constexpr float kGuidance = 12.0f, kGuideFrom = 0.2f, kGuideTo = 0.8f; // what its makers recommend
constexpr float kNoise = 2.0f;

constexpr int64_t kCheckSide = 384, kCheckRows = 24 * 24 + 1;

constexpr size_t kGraphNodes = 512;
constexpr int32_t kHotThreads = 2;
// Every block takes the same time, so each says how fast a setup is.
constexpr SpeedTuner::Pace kPace = {.trial = 2, .check_after = 40, .settle = true};

double seconds_since(Clock::time_point start) { return std::chrono::duration<double>(Clock::now() - start).count(); }

[[noreturn]] void fail(const char *why) { throw std::runtime_error(why); }

// Queries, keys or values of the text rows and the picture tiles as attention wants them: one head after the other.
// Queries and keys are brought to one length and turned by their place, in the same pass.
struct Gather {
    int64_t part;                      // 0 queries, 1 keys, 2 values
    const std::vector<float> *turns;   // for each row 32 cosines, then 32 sines; null for values
};

void gather(ggml_tensor *out, int ith, int nth, void *userdata) {
    const auto &how = *static_cast<const Gather *>(userdata);
    const ggml_tensor *lead = out->src[0], *tiles = out->src[1];
    const auto *scale = how.turns ? static_cast<const float *>(out->src[2]->data) : nullptr;
    const int64_t rows = out->ne[1], n_lead = lead->ne[1];
    const int64_t from = rows * ith / nth, to = rows * (ith + 1) / nth;
    constexpr int64_t half = kHeadWidth / 2;
    const int64_t heads = out->ne[2];
    for (int64_t row = from; row < to; ++row) {
        const ggml_tensor *source = row < n_lead ? lead : tiles;
        const auto *in = reinterpret_cast<const float *>(
                static_cast<const char *>(source->data) + static_cast<size_t>(row < n_lead ? row : row - n_lead) * source->nb[1]);
        in += how.part * heads * kHeadWidth;
        const float *turn = how.turns ? how.turns->data() + row * kHeadWidth : nullptr;
        for (int64_t head = 0; head < heads; ++head, in += kHeadWidth) {
            float *to_row = static_cast<float *>(out->data) + (head * rows + row) * kHeadWidth;
            if (!turn) {
                std::memcpy(to_row, in, kHeadWidth * sizeof(float));
                continue;
            }
            float sum = 0.0f;
            for (int64_t i = 0; i < kHeadWidth; ++i) sum += in[i] * in[i];
            const float length = 1.0f / std::sqrt(sum / static_cast<float>(kHeadWidth) + 1e-6f);
            for (int64_t i = 0; i < half; ++i) {
                const float a = in[i] * length * scale[i], b = in[i + half] * length * scale[i + half];
                to_row[i] = a * turn[i] - b * turn[i + half];
                to_row[i + half] = b * turn[i] + a * turn[i + half];
            }
        }
    }
}

void add_turn(std::vector<float> &out, const std::vector<float> &angles) {
    for (const float angle : angles) out.push_back(std::cos(angle));
    for (const float angle : angles) out.push_back(std::sin(angle));
}

// A row of text is turned by how far along it is.
std::vector<float> text_turns() {
    std::vector<float> out;
    for (int64_t row = 0; row < kLead; ++row) {
        std::vector<float> angles;
        for (int i = 0; i < 32; ++i) angles.push_back(static_cast<float>(row) / std::pow(10000.0f, static_cast<float>(i) / 32.0f));
        add_turn(out, angles);
    }
    return out;
}

// The facts are not turned, a tile is turned by how far down and how far right it is.
std::vector<float> all_turns() {
    std::vector<float> out = text_turns();
    for (int64_t row = 0; row < kFactRows; ++row) {
        for (int64_t i = 0; i < kHeadWidth; ++i) out[static_cast<size_t>(row * kHeadWidth + i)] = i < kHeadWidth / 2 ? 1.0f : 0.0f;
    }
    for (int64_t y = 0; y < kSide; ++y) {
        for (int64_t x = 0; x < kSide; ++x) {
            std::vector<float> angles;
            for (const int64_t place : {y, x}) {
                for (int i = 0; i < 16; ++i) angles.push_back(static_cast<float>(place) / std::pow(10000.0f, static_cast<float>(i) / 16.0f));
            }
            add_turn(out, angles);
        }
    }
    return out;
}

std::vector<float> tile_places(int64_t width) {
    std::vector<float> out;
    const int64_t quarter = width / 4;
    for (int64_t y = 0; y < kSide; ++y) {
        for (int64_t x = 0; x < kSide; ++x) {
            for (const int64_t place : {x, y}) {
                std::vector<float> angles;
                for (int64_t i = 0; i < quarter; ++i) {
                    angles.push_back(static_cast<float>(place) / std::pow(10000.0f, static_cast<float>(i) / static_cast<float>(quarter)));
                }
                for (const float angle : angles) out.push_back(std::sin(angle));
                for (const float angle : angles) out.push_back(std::cos(angle));
            }
        }
    }
    return out;
}

std::vector<float> as_waves(float number) {
    std::vector<float> angles;
    for (int i = 0; i < 128; ++i) angles.push_back(number * std::exp(-std::log(10000.0f) * static_cast<float>(i) / 128.0f));
    std::vector<float> out;
    add_turn(out, angles);
    return out;
}

} // namespace

std::vector<float> noise(uint64_t seed) {
    std::mt19937_64 source(seed);
    std::normal_distribution<float> normal;
    std::vector<float> out(static_cast<size_t>(3 * kPictureSide * kPictureSide));
    for (float &point : out) point = normal(source) * kNoise;
    return out;
}

std::vector<uint8_t> to_rgb(const std::vector<float> &points) {
    constexpr size_t all = static_cast<size_t>(kPictureSide) * kPictureSide;
    std::vector<uint8_t> out(all * 3);
    for (size_t i = 0; i < all; ++i) {
        for (size_t colour = 0; colour < 3; ++colour) {
            const float value = std::clamp(points[colour * all + i], -1.0f, 1.0f) * 127.5f + 128.0f;
            out[i * 3 + colour] = static_cast<uint8_t>(std::min(value, 255.0f));
        }
    }
    return out;
}

std::vector<float> shrink(const std::vector<uint8_t> &rgb, int32_t from, int32_t to) {
    const double ratio = static_cast<double>(from) / to, reach = 2.0 * std::max(1.0, ratio);
    const auto weight = [](double x) {
        x = std::fabs(x);
        if (x < 1.0) return (1.5 * x - 2.5) * x * x + 1.0;
        return x < 2.0 ? ((-0.5 * x + 2.5) * x - 4.0) * x + 2.0 : 0.0;
    };
    struct Share {
        int32_t first = 0;
        std::vector<float> weights;
    };
    std::vector<Share> shares(static_cast<size_t>(to));
    for (int32_t i = 0; i < to; ++i) {
        const double centre = (i + 0.5) * ratio;
        const int32_t first = std::max(0, static_cast<int32_t>(centre - reach + 0.5));
        const int32_t last = std::min(from, static_cast<int32_t>(centre + reach + 0.5));
        double sum = 0.0;
        std::vector<double> parts;
        for (int32_t j = first; j < last; ++j) {
            parts.push_back(weight((j + 0.5 - centre) / std::max(1.0, ratio)));
            sum += parts.back();
        }
        shares[static_cast<size_t>(i)].first = first;
        for (const double part : parts) shares[static_cast<size_t>(i)].weights.push_back(static_cast<float>(part / sum));
    }
    const auto size = [](int32_t a, int32_t b) { return static_cast<size_t>(a) * static_cast<size_t>(b) * 3; };
    std::vector<float> narrow(size(from, to)), out(size(to, to));
    for (int32_t y = 0; y < from; ++y) {
        for (int32_t x = 0; x < to; ++x) {
            const Share &share = shares[static_cast<size_t>(x)];
            for (size_t c = 0; c < 3; ++c) {
                float sum = 0.0f;
                for (size_t k = 0; k < share.weights.size(); ++k) {
                    sum += share.weights[k] * rgb[size(y, from) + (static_cast<size_t>(share.first) + k) * 3 + c];
                }
                narrow[size(y, to) + static_cast<size_t>(x) * 3 + c] = std::clamp(sum, 0.0f, 255.0f);
            }
        }
    }
    for (int32_t y = 0; y < to; ++y) {
        const Share &share = shares[static_cast<size_t>(y)];
        for (size_t x = 0; x < static_cast<size_t>(to) * 3; ++x) {
            float sum = 0.0f;
            for (size_t k = 0; k < share.weights.size(); ++k) sum += share.weights[k] * narrow[size(share.first + static_cast<int32_t>(k), to) + x];
            out[size(y, to) + x] = std::clamp(sum, 0.0f, 255.0f);
        }
    }
    return out;
}

bool read_text(const PictureOrder &order, Text *out, std::string *why) {
    llama_model_params model_params = llama_model_default_params();
    model_params.use_extra_bufts = false; // read once and gone again: rearranging it would take longer
    const llama_model_ptr model(llama_model_load_from_file(order.words_file.c_str(), model_params));
    if (!model) {
        *why = "the part that reads the request cannot be loaded";
        return false;
    }
    llama_context_params params = llama_context_default_params();
    params.n_ctx = kTextRows;
    params.n_batch = kTextRows;
    params.n_ubatch = kTextRows;
    params.n_threads = std::min(4, order.max_threads);
    params.n_threads_batch = params.n_threads;
    params.embeddings = true;
    params.pooling_type = LLAMA_POOLING_TYPE_NONE;
    const llama_context_ptr ctx(llama_init_from_model(model.get(), params));
    if (!ctx) {
        *why = "the part that reads the request has too little memory";
        return false;
    }
    // As text only: nothing that someone wrote may act as a mark of the model.
    out->tokens = common_tokenize(llama_model_get_vocab(model.get()), order.text, /*add_special=*/true, /*parse_special=*/false);
    if (out->tokens.empty()) {
        *why = "the request cannot be read";
        return false;
    }
    if (out->tokens.size() > static_cast<size_t>(kTextRows)) { // keeps the mark that ends every text
        out->tokens[kTextRows - 1] = out->tokens.back();
        out->tokens.resize(kTextRows);
    }
    common_batch batch(ctx.get());
    for (size_t i = 0; i < out->tokens.size(); ++i) batch.add(out->tokens[i], static_cast<llama_pos>(i), 0, true);
    if (llama_process(ctx.get(), LLAMA_PROCESS_TYPE_ENCODE, batch.get()) != 0) {
        *why = "the request cannot be read";
        return false;
    }
    out->width = llama_model_n_embd(model.get());
    for (size_t i = 0; i < out->tokens.size(); ++i) {
        const float *row = llama_get_embeddings_ith(ctx.get(), static_cast<int32_t>(i));
        if (row == nullptr) {
            *why = "the request cannot be read";
            return false;
        }
        out->rows.insert(out->rows.end(), row, row + out->width);
    }
    return true;
}

struct Painter::Body {
    const PictureOrder &order;

    ggml_backend_ptr backend;
    std::map<std::string, ggml_tensor *> weights;
    ggml_context_ptr weights_ctx;
    std::vector<ggml_backend_buffer_ptr> weight_buffers;

    // What goes from one graph to the next.
    ggml_context_ptr state_ctx;
    ggml_backend_buffer_ptr state_buffer;
    ggml_tensor *lead0 = nullptr; // the text as the first block gets it, the same in all four steps
    ggml_tensor *lead = nullptr;
    ggml_tensor *tiles = nullptr;

    std::vector<float> text_places = text_turns(), all_places = all_turns();
    const Gather text_parts[3] = {{0, &text_places}, {1, &text_places}, {2, nullptr}};
    const Gather all_parts[3] = {{0, &all_places}, {1, &all_places}, {2, nullptr}};

    int64_t width = 0; // of one row
    int64_t check_width = 0;
    int text_blocks = 0, blocks = 0, check_blocks = 0;

    CorePools pools;
    SpeedTuner tuner{{{}}, kPace};
    CoreSetup last{};

    explicit Body(const PictureOrder &o) : order(o) {
        CoreLayout &layout = cores;
        layout = o.cores;
        std::erase_if(layout.fast, [](int32_t core) { return core < 0 || core >= GGML_MAX_N_THREADS; });
        const int32_t most = std::clamp(o.max_threads, 1, std::max(1, layout.total));
        const auto setups = core_setups(layout.total, static_cast<int32_t>(layout.fast.size()), most);
        tuner = SpeedTuner(setups, kPace, setups.size() - 1);
        pools.remember_home();
    }
    ~Body() {
        // The pools' threads end with the pools, after nothing uses them any more.
        if (backend) use_pool(nullptr);
        pools.sleep();
        pools.go_home();
    }
    CoreLayout cores;

    ggml_tensor *w(const std::string &name) const {
        const auto found = weights.find(name);
        if (found == weights.end()) fail("a part of the picture model is missing");
        return found->second;
    }

    void expect(const std::string &name, int64_t width, int64_t rows) const {
        const ggml_tensor *t = w(name);
        if (t->ne[0] != width || t->ne[1] * t->ne[2] * t->ne[3] != rows) fail("a part of the picture model has another size");
    }

    void use_pool(ggml_threadpool *pool) const {
        if (const auto set = cpu_function<void(ggml_backend_t, ggml_threadpool_t)>("ggml_backend_cpu_set_threadpool")) set(backend.get(), pool);
    }

    void use(const CoreSetup &setup) {
        last = setup;
        if (pools.active == setup) return;
        pools.go_home(); // New threads start where their maker is, so this comes before get().
        if (const auto set = cpu_function<void(ggml_backend_t, int)>("ggml_backend_set_n_threads")) set(backend.get(), setup.threads);
        use_pool(pools.get(setup, cores));
        pools.active = setup;
    }

    // Builds a graph, gives it memory and runs it. `fill` sets the inputs, `take` reads the results.
    struct Graph {
        ggml_context_ptr ctx{ggml_init({ggml_tensor_overhead() * kGraphNodes * 2 + ggml_graph_overhead_custom(kGraphNodes, false), nullptr, true})};
        ggml_cgraph *nodes = ggml_new_graph_custom(ctx.get(), kGraphNodes, false);
        std::vector<std::pair<ggml_tensor *, std::vector<float>>> inputs;

        ggml_tensor *input(int64_t width, int64_t rows, std::vector<float> values) {
            ggml_tensor *t = ggml_new_tensor_2d(ctx.get(), GGML_TYPE_F32, width, rows);
            if (static_cast<int64_t>(values.size()) != ggml_nelements(t)) fail("the picture maker has a number too few");
            ggml_set_input(t);
            inputs.emplace_back(t, std::move(values));
            return t;
        }
    };
    ggml_gallocr_ptr room;

    void run(Graph &graph) {
        if (!room) room.reset(ggml_gallocr_new(ggml_backend_get_default_buffer_type(backend.get())));
        if (!ggml_gallocr_alloc_graph(room.get(), graph.nodes)) fail("there is too little memory for a picture");
        for (const auto &[tensor, values] : graph.inputs) ggml_backend_tensor_set(tensor, values.data(), 0, ggml_nbytes(tensor));
        if (ggml_backend_graph_compute(backend.get(), graph.nodes) != GGML_STATUS_SUCCESS) fail("the picture could not be computed");
    }

    void load() {
        // Where ggml keeps numbers that it rearranged for this processor, and the plain place for the rest.
        const ggml_backend_dev_t cpu = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
        if (cpu == nullptr) fail("the maths library is missing");
        backend.reset(ggml_backend_dev_init(cpu, nullptr));
        if (!backend) fail("the maths library cannot start");
        std::vector<ggml_backend_buffer_type_t> places;
        if (const auto extra = cpu_function<ggml_backend_buffer_type_t *(ggml_backend_dev_t)>("ggml_backend_dev_get_extra_bufts")) {
            for (ggml_backend_buffer_type_t *place = extra(cpu); place && *place; ++place) places.push_back(*place);
        }
        const ggml_backend_buffer_type_t plain = ggml_backend_get_default_buffer_type(backend.get());

        ggml_context *found = nullptr;
        const gguf_context_ptr file(gguf_init_from_file(order.painter_file.c_str(), {/*no_alloc=*/true, &found}));
        const ggml_context_ptr names(found);
        if (!file) fail("the picture model cannot be read");
        const int64_t format = gguf_find_key(file.get(), kPictureFormatKey);
        if (format < 0 || gguf_get_kv_type(file.get(), format) != GGUF_TYPE_UINT32 || gguf_get_val_u32(file.get(), format) != kPictureFormat) {
            fail("the picture model is not one that this version can read");
        }
        const int64_t count = gguf_get_n_tensors(file.get());
        weights_ctx.reset(ggml_init({ggml_tensor_overhead() * static_cast<size_t>(count + 1), nullptr, true}));
        std::map<ggml_backend_buffer_type_t, std::vector<ggml_tensor *>> by_place;
        for (int64_t i = 0; i < count; ++i) {
            const char *name = gguf_get_tensor_name(file.get(), i);
            ggml_tensor *t = ggml_dup_tensor(weights_ctx.get(), ggml_get_tensor(names.get(), name));
            ggml_set_name(t, name);
            weights[name] = t;
            ggml_backend_buffer_type_t place = plain;
            if (t->type == GGML_TYPE_Q8_0) {
                for (const auto candidate : places) {
                    if (can_multiply(t, candidate, cpu)) {
                        place = candidate;
                        break;
                    }
                }
            }
            by_place[place].push_back(t);
        }
        for (const auto &[place, tensors] : by_place) {
            size_t size = 0;
            const size_t step = ggml_backend_buft_get_alignment(place);
            for (const ggml_tensor *t : tensors) size += GGML_PAD(ggml_backend_buft_get_alloc_size(place, t), step);
            ggml_backend_buffer_t buffer = ggml_backend_buft_alloc_buffer(place, size + step);
            if (!buffer) fail("there is too little memory for the picture model");
            weight_buffers.emplace_back(buffer);
            ggml_backend_buffer_set_usage(buffer, GGML_BACKEND_BUFFER_USAGE_WEIGHTS);
            ggml_tallocr into = ggml_tallocr_new(buffer);
            for (ggml_tensor *t : tensors) {
                if (ggml_tallocr_alloc(&into, t) != GGML_STATUS_SUCCESS) fail("there is too little memory for the picture model");
            }
        }
        const std::unique_ptr<FILE, int (*)(FILE *)> data(std::fopen(order.painter_file.c_str(), "rb"), std::fclose);
        if (!data) fail("the picture model cannot be read");
        std::vector<char> bytes;
        for (int64_t i = 0; i < count; ++i) {
            ggml_tensor *t = weights[gguf_get_tensor_name(file.get(), i)];
            bytes.resize(ggml_nbytes(t));
            const auto at = static_cast<off_t>(gguf_get_data_offset(file.get()) + gguf_get_tensor_offset(file.get(), i));
            if (fseeko(data.get(), at, SEEK_SET) != 0 || std::fread(bytes.data(), 1, bytes.size(), data.get()) != bytes.size()) {
                fail("the picture model is damaged");
            }
            ggml_backend_tensor_set(t, bytes.data(), 0, bytes.size());
        }
        check_parts();

        state_ctx.reset(ggml_init({ggml_tensor_overhead() * 4, nullptr, true}));
        lead0 = ggml_new_tensor_2d(state_ctx.get(), GGML_TYPE_F32, width, kLead);
        lead = ggml_new_tensor_2d(state_ctx.get(), GGML_TYPE_F32, width, kLead);
        tiles = ggml_new_tensor_2d(state_ctx.get(), GGML_TYPE_F32, width, kTiles);
        state_buffer.reset(ggml_backend_alloc_ctx_tensors(state_ctx.get(), backend.get()));
        if (!state_buffer) fail("there is too little memory for a picture");
        use(tuner.current());
    }

    // Every size that the graphs rely on.
    void check_parts() {
        const auto count_blocks = [&](const std::string &prefix, const std::string &part) {
            int n = 0;
            while (weights.contains(prefix + std::to_string(n) + part)) ++n;
            return n;
        };
        width = w("net.img_embedder.proj2.weight")->ne[1];
        text_blocks = count_blocks("net.txt_preamble_blocks.", ".qkv.weight");
        blocks = count_blocks("net.double_blocks.", ".img_qkv.weight");
        check_width = w("check.cls_token")->ne[0];
        check_blocks = count_blocks("check.blocks.", ".attn.qkv.weight");
        if (width % kHeadWidth != 0 || check_width % kHeadWidth != 0 || blocks == 0) fail("a part of the picture model has another size");

        const auto matrix = [&](const std::string &name, int64_t in, int64_t out, bool bias) {
            expect(name + ".weight", in, out);
            if (bias) expect(name + ".bias", out, 1);
        };
        const auto wide = [&](const std::string &name) {
            const int64_t inside = w(name + ".w2.weight")->ne[0];
            matrix(name + ".w1", width, inside, false);
            matrix(name + ".w3", width, inside, false);
            matrix(name + ".w2", inside, width, false);
        };
        const int64_t patch = w("net.img_embedder.proj1.weight")->ne[1];
        const int64_t text_width = w("net.txt_embedder.weight")->ne[0];
        matrix("net.img_embedder.proj1", kTilePoints, patch, false);
        matrix("net.img_embedder.proj2", patch, width, true);
        matrix("net.txt_embedder", text_width, width, false);
        matrix("net.aux_pooled_embedder", text_width, width, false);
        for (const char *name : {"net.pooled_mask_embedding", "net.text_mask_embedding"}) expect(name, width, 1);
        const std::pair<const char *, int64_t> facts[] = {{"context", 8}, {"omega", 4}, {"t_min", 2}, {"t_max", 2}, {"time", 4}};
        for (const auto &[name, rows] : facts) expect("net." + std::string(name) + "_tokens", width, rows);
        for (const std::string name : {"h", "omega", "t_min", "t_max"}) {
            matrix("net." + name + "_embedder.mlp.0", 256, width, true);
            matrix("net." + name + "_embedder.mlp.2", width, width, true);
        }
        for (int i = 0; i < text_blocks; ++i) {
            const std::string block = "net.txt_preamble_blocks." + std::to_string(i) + ".";
            for (const char *name : {"norm1", "norm2"}) expect(block + name + ".weight", width, 1);
            for (const char *name : {"q_norm", "k_norm"}) expect(block + name + ".weight", kHeadWidth, 1);
            matrix(block + "qkv", width, width * 3, true);
            matrix(block + "attn_proj", width, width, true);
            wide(block + "mlp");
        }
        for (int i = 0; i < blocks; ++i) {
            const std::string block = "net.double_blocks." + std::to_string(i) + ".";
            for (const char *name : {"q_norm", "k_norm"}) expect(block + name + ".weight", kHeadWidth, 1);
            for (const std::string side : {"img", "txt"}) {
                for (const char *name : {"_norm1", "_norm2"}) expect(block + side + name + ".weight", width, 1);
                matrix(block + side + "_qkv", width, width * 3, true);
                matrix(block + side + "_attn_proj", width, width, true);
                wide(block + side + "_mlp");
            }
        }
        expect("net.final_layer.norm_final.weight", width, 1);
        matrix("net.final_layer.linear", width, kTilePoints, true);

        matrix("check.patch_embed.proj", kTilePoints, check_width, true);
        expect("check.pos_embed", check_width, kCheckRows);
        for (int i = 0; i < check_blocks; ++i) {
            const std::string block = "check.blocks." + std::to_string(i) + ".";
            const int64_t inside = w(block + "mlp.fc2.weight")->ne[0];
            for (const char *name : {"norm1", "norm2"}) matrix(block + name, check_width, 1, false);
            for (const char *name : {"norm1", "norm2"}) expect(block + name + ".bias", check_width, 1);
            matrix(block + "attn.qkv", check_width, check_width * 3, true);
            matrix(block + "attn.proj", check_width, check_width, true);
            matrix(block + "mlp.fc1", check_width, inside, true);
            matrix(block + "mlp.fc2", inside, check_width, true);
        }
        expect("check.norm.weight", check_width, 1);
        expect("check.norm.bias", check_width, 1);
        matrix("check.head", check_width, 2, true);
    }

    static bool can_multiply(const ggml_tensor *weight, ggml_backend_buffer_type_t place, ggml_backend_dev_t device) {
        const ggml_context_ptr ctx(ggml_init({ggml_tensor_overhead() * 8, nullptr, true}));
        const ggml_backend_buffer_ptr empty(ggml_backend_buft_alloc_buffer(place, 0));
        ggml_tensor *w = ggml_dup_tensor(ctx.get(), weight);
        ggml_tensor *product = ggml_mul_mat(ctx.get(), w, ggml_new_tensor_2d(ctx.get(), GGML_TYPE_F32, weight->ne[0], 512));
        w->buffer = empty.get();
        return ggml_backend_dev_supports_op(device, product);
    }

    ggml_tensor *linear(ggml_context *g, const std::string &name, ggml_tensor *x) const {
        x = ggml_mul_mat(g, w(name + ".weight"), x);
        const auto bias = weights.find(name + ".bias");
        return bias == weights.end() ? x : ggml_add(g, x, bias->second);
    }
    ggml_tensor *even(ggml_context *g, const std::string &name, ggml_tensor *x) const {
        return ggml_mul(g, ggml_rms_norm(g, x, 1e-6f), w(name + ".weight"));
    }
    ggml_tensor *widen(ggml_context *g, const std::string &name, ggml_tensor *x) const {
        return linear(g, name + ".w2", ggml_swiglu_split(g, linear(g, name + ".w1", x), linear(g, name + ".w3", x)));
    }

    // Lets every row look at every other. `more` is null when there is only text.
    ggml_tensor *attend(ggml_context *g, const std::string &block, ggml_tensor *some, ggml_tensor *more, const Gather *parts) const {
        const int64_t rows = some->ne[1] + (more ? more->ne[1] : 0);
        const auto part = [&](int i) {
            ggml_tensor *args[] = {some, more ? more : some, i < 2 ? w(block + (i == 0 ? "q_norm.weight" : "k_norm.weight")) : some};
            return ggml_custom_4d(g, GGML_TYPE_F32, kHeadWidth, rows, width / kHeadWidth, 1, args, 3, gather, GGML_N_TASKS_MAX, const_cast<Gather *>(parts + i));
        };
        ggml_tensor *out = ggml_flash_attn_ext(g, part(0), part(1), part(2), nullptr, 1.0f / std::sqrt(static_cast<float>(kHeadWidth)), 0.0f, 0.0f);
        return ggml_reshape_2d(g, out, width, rows);
    }

    ggml_tensor *waves(Graph &graph, const std::string &name, float number) const {
        ggml_context *g = graph.ctx.get();
        ggml_tensor *x = linear(g, "net." + name + "_embedder.mlp.0", graph.input(256, 1, as_waves(number)));
        return ggml_add(g, w("net." + name + "_tokens"), linear(g, "net." + name + "_embedder.mlp.2", ggml_silu(g, x)));
    }

    // What stays the same in all four steps.
    void begin(const Text &text) {
        const auto count = static_cast<int64_t>(text.tokens.size());
        if (text.width != w("net.txt_embedder.weight")->ne[0]) fail("the two parts of the picture model do not belong together");
        std::vector<float> whole(static_cast<size_t>(text.width), 0.0f);
        for (size_t i = 0; i < text.rows.size(); ++i) whole[i % whole.size()] += text.rows[i] / static_cast<float>(kTextRows);

        Graph graph;
        ggml_context *g = graph.ctx.get();
        ggml_tensor *sense = linear(g, "net.aux_pooled_embedder", graph.input(text.width, 1, whole));
        const float empty = 1.0f - static_cast<float>(count) / static_cast<float>(kTextRows);
        sense = ggml_add(g, sense, ggml_scale(g, w("net.pooled_mask_embedding"), empty));
        ggml_tensor *rows = ggml_add(g, w("net.context_tokens"), sense);
        rows = ggml_concat(g, rows, waves(graph, "omega", 1.0f - 1.0f / kGuidance), 1);
        rows = ggml_concat(g, rows, waves(graph, "t_min", kGuideFrom), 1);
        rows = ggml_concat(g, rows, waves(graph, "t_max", kGuideTo), 1);
        rows = ggml_concat(g, rows, ggml_add(g, w("net.time_tokens"), time(graph)), 1);
        rows = ggml_concat(g, rows, linear(g, "net.txt_embedder", graph.input(text.width, count, text.rows)), 1);
        if (count < kTextRows) {
            ggml_tensor *mark = w("net.text_mask_embedding");
            rows = ggml_concat(g, rows, ggml_repeat_4d(g, mark, width, kTextRows - count, 1, 1), 1);
        }
        for (int i = 0; i < text_blocks; ++i) {
            const std::string block = "net.txt_preamble_blocks." + std::to_string(i) + ".";
            rows = ggml_add(g, rows, linear(g, block + "attn_proj", attend(g, block, linear(g, block + "qkv", even(g, block + "norm1", rows)), nullptr, text_parts)));
            rows = ggml_add(g, rows, widen(g, block + "mlp", even(g, block + "norm2", rows)));
        }
        ggml_build_forward_expand(graph.nodes, ggml_cpy(g, rows, lead0));
        run(graph);
    }

    ggml_tensor *time(Graph &graph) const {
        ggml_context *g = graph.ctx.get();
        return linear(g, "net.h_embedder.mlp.2", ggml_silu(g, linear(g, "net.h_embedder.mlp.0", graph.input(256, 1, as_waves(1.0f / kSteps)))));
    }

    void look(const std::vector<float> &points) {
        std::vector<float> cut(points.size());
        size_t at = 0;
        for (int64_t row = 0; row < kSide; ++row) {
            for (int64_t column = 0; column < kSide; ++column) {
                for (int64_t colour = 0; colour < 3; ++colour) {
                    for (int64_t y = 0; y < kTile; ++y) {
                        const int64_t from = (colour * kPictureSide + row * kTile + y) * kPictureSide + column * kTile;
                        std::copy_n(points.begin() + from, kTile, cut.begin() + static_cast<ptrdiff_t>(at));
                        at += kTile;
                    }
                }
            }
        }
        Graph graph;
        ggml_context *g = graph.ctx.get();
        ggml_tensor *x = linear(g, "net.img_embedder.proj2", linear(g, "net.img_embedder.proj1", graph.input(kTilePoints, kTiles, std::move(cut))));
        x = ggml_add(g, x, graph.input(width, kTiles, tile_places(width)));
        ggml_build_forward_expand(graph.nodes, ggml_cpy(g, x, tiles));
        ggml_build_forward_expand(graph.nodes, ggml_cpy(g, lead0, lead));
        run(graph);
    }

    void block(int number) {
        const std::string name = "net.double_blocks." + std::to_string(number) + ".";
        Graph graph;
        ggml_context *g = graph.ctx.get();
        ggml_tensor *seen = attend(g, name, linear(g, name + "txt_qkv", even(g, name + "txt_norm1", lead)),
                                   linear(g, name + "img_qkv", even(g, name + "img_norm1", tiles)), all_parts);
        const auto rows = [&](int64_t from, int64_t count) {
            return ggml_view_2d(g, seen, width, count, seen->nb[1], static_cast<size_t>(from) * seen->nb[1]);
        };
        ggml_tensor *x = ggml_add(g, tiles, linear(g, name + "img_attn_proj", rows(kLead, kTiles)));
        x = ggml_add(g, x, widen(g, name + "img_mlp", even(g, name + "img_norm2", x)));
        ggml_tensor *text = nullptr;
        if (number + 1 < blocks) { // nothing reads the text after the last block
            text = ggml_add(g, lead, linear(g, name + "txt_attn_proj", rows(0, kLead)));
            text = ggml_add(g, text, widen(g, name + "txt_mlp", even(g, name + "txt_norm2", text)));
            ggml_build_forward_expand(graph.nodes, text);
        }
        ggml_build_forward_expand(graph.nodes, x);
        // Both are written only after everything that reads the old ones.
        ggml_build_forward_expand(graph.nodes, ggml_cpy(g, x, tiles));
        if (text) ggml_build_forward_expand(graph.nodes, ggml_cpy(g, text, lead));
        run(graph);
    }

    // Goes a quarter of the way from the noise to the picture that the model sees in it.
    void step(int number, std::vector<float> &points) {
        Graph graph;
        ggml_context *g = graph.ctx.get();
        ggml_tensor *out = linear(g, "net.final_layer.linear", even(g, "net.final_layer.norm_final", tiles));
        ggml_set_output(out);
        ggml_build_forward_expand(graph.nodes, out);
        run(graph);
        std::vector<float> seen(points.size());
        ggml_backend_tensor_get(out, seen.data(), 0, ggml_nbytes(out));
        const float time = 1.0f - static_cast<float>(number) / kSteps;
        const float share = (1.0f / kSteps) / std::max(time, 0.05f);
        size_t at = 0;
        for (int64_t row = 0; row < kPictureSide; row += kTile) {
            for (int64_t column = 0; column < kPictureSide; column += kTile) {
                for (int64_t y = 0; y < kTile; ++y) {
                    for (int64_t x = 0; x < kTile; ++x) {
                        for (int64_t colour = 0; colour < 3; ++colour) {
                            float &point = points[static_cast<size_t>((colour * kPictureSide + row + y) * kPictureSide + column + x)];
                            point -= share * (point - seen[at++]);
                            if (!std::isfinite(point)) fail("the picture could not be computed");
                        }
                    }
                }
            }
        }
    }

    float unfit(const std::vector<uint8_t> &rgb) {
        const std::vector<float> small = shrink(rgb, kPictureSide, kCheckSide);
        std::vector<float> cut;
        cut.reserve(small.size());
        for (int64_t row = 0; row < kCheckSide; row += kTile) {
            for (int64_t column = 0; column < kCheckSide; column += kTile) {
                for (int64_t colour = 0; colour < 3; ++colour) {
                    for (int64_t y = 0; y < kTile; ++y) {
                        for (int64_t x = 0; x < kTile; ++x) {
                            // To whole numbers and from -1 to 1, as the pictures it learned from.
                            const float value = std::round(small[static_cast<size_t>(((row + y) * kCheckSide + column + x) * 3 + colour)]);
                            cut.push_back(value / 127.5f - 1.0f);
                        }
                    }
                }
            }
        }
        Graph graph;
        ggml_context *g = graph.ctx.get();
        const auto norm = [&](const std::string &name, ggml_tensor *x) {
            return ggml_add(g, ggml_mul(g, ggml_norm(g, x, 1e-6f), w(name + ".weight")), w(name + ".bias"));
        };
        ggml_tensor *x = linear(g, "check.patch_embed.proj", graph.input(kTilePoints, kCheckRows - 1, std::move(cut)));
        x = ggml_add(g, ggml_concat(g, ggml_reshape_2d(g, w("check.cls_token"), check_width, 1), x, 1),
                     ggml_reshape_2d(g, w("check.pos_embed"), check_width, kCheckRows));
        const int64_t check_heads = check_width / kHeadWidth;
        for (int i = 0; i < check_blocks; ++i) {
            const std::string name = "check.blocks." + std::to_string(i) + ".";
            ggml_tensor *all = linear(g, name + "attn.qkv", norm(name + "norm1", x));
            const auto part = [&](size_t n) {
                ggml_tensor *t = ggml_view_3d(g, all, kHeadWidth, check_heads, kCheckRows, kHeadWidth * sizeof(float), all->nb[1], n * static_cast<size_t>(check_width) * sizeof(float));
                return ggml_cont(g, ggml_permute(g, t, 0, 2, 1, 3));
            };
            ggml_tensor *seen = ggml_flash_attn_ext(g, part(0), part(1), part(2), nullptr, 1.0f / std::sqrt(static_cast<float>(kHeadWidth)), 0.0f, 0.0f);
            x = ggml_add(g, x, linear(g, name + "attn.proj", ggml_reshape_2d(g, seen, check_width, kCheckRows)));
            x = ggml_add(g, x, linear(g, name + "mlp.fc2", ggml_gelu_erf(g, linear(g, name + "mlp.fc1", norm(name + "norm2", x)))));
        }
        // The first row is the one that sums up the picture. The first answer is "not safe".
        ggml_tensor *answer = ggml_soft_max(g, linear(g, "check.head", ggml_view_2d(g, norm("check.norm", x), check_width, 1, x->nb[1], 0)));
        ggml_set_output(answer);
        ggml_build_forward_expand(graph.nodes, answer);
        run(graph);
        float answers[2] = {};
        ggml_backend_tensor_get(answer, answers, 0, sizeof(answers));
        // Anything that is not a clear number counts as unfit.
        return answers[0] >= 0.0f && answers[0] <= 1.0f ? answers[0] : 1.0f;
    }

    PictureEnd paint(const Text &text, std::vector<float> &points) {
        const int32_t all = 1 + kSteps * (blocks + 1);
        int32_t done = 0;
        PictureEnd end = PictureEnd::kDone;
        // Between two pieces of work, so a Stop is heard within a fraction of a second.
        const auto may_go_on = [&] {
            if (order.stopped && order.stopped()) end = PictureEnd::kStopped;
            const int32_t heat = order.heat ? order.heat() : 0;
            if (heat >= kHeatCritical) end = PictureEnd::kTooHot;
            tuner.limit_threads(heat >= kHeatSevere ? kHotThreads : 0);
            if (order.progress) order.progress(done, all);
            ++done;
            return end == PictureEnd::kDone;
        };
        if (!may_go_on()) return end;
        begin(text);
        for (int number = 0; number < kSteps; ++number) {
            if (!may_go_on()) return end;
            look(points);
            for (int i = 0; i < blocks; ++i) {
                if (!may_go_on()) return end;
                use(tuner.current());
                const auto start = Clock::now();
                block(i);
                if (i + 1 < blocks) tuner.report(1, seconds_since(start)); // the last block does less
            }
            step(number, points);
        }
        if (order.progress) order.progress(all, all);
        return end;
    }
};

Painter::Painter(const PictureOrder &order) : body_(new Body(order)) {}
Painter::~Painter() { delete body_; }
void Painter::load() { body_->load(); }
PictureEnd Painter::paint(const Text &text, std::vector<float> &points) { return body_->paint(text, points); }
float Painter::unfit(const std::vector<uint8_t> &rgb) { return body_->unfit(rgb); }
std::string Painter::setup() const { return setup_name(body_->last); }

} // namespace pictures

Picture make_picture(const PictureOrder &order) {
    Picture out;
    const auto start = pictures::Clock::now();
    try {
        pictures::Text text;
        if (!pictures::read_text(order, &text, &out.why)) return out;
        out.text_tokens = static_cast<int32_t>(text.tokens.size());
        pictures::Painter painter(order);
        painter.load();
        std::vector<float> points = pictures::noise(order.seed);
        out.end = painter.paint(text, points);
        out.setup = painter.setup();
        if (out.end == PictureEnd::kDone) {
            out.rgb = pictures::to_rgb(points);
            out.unfit = painter.unfit(out.rgb);
            if (!(out.unfit < kUnfitFrom)) { // it never leaves this function
                out.rgb.clear();
                out.end = PictureEnd::kNotFitting;
            }
        }
    } catch (const std::exception &e) { // also std::bad_alloc
        out.end = PictureEnd::kFailed;
        out.why = e.what();
        out.rgb.clear();
    }
    out.seconds = pictures::seconds_since(start);
    return out;
}

} // namespace elvyn
