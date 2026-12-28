#include "elvyn_picture_files.h"

#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <functional>
#include <memory>
#include <stdexcept>
#include <vector>

#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include <nlohmann/json.hpp>

#include "ggml.h"
#include "gguf.h"

namespace elvyn {
namespace {

using Json = nlohmann::json;

[[noreturn]] void fail(const std::string &why) { throw std::runtime_error(why); }

// A downloaded weights file: eight bytes that give the length of a JSON list, the list, then the numbers.
class Safetensors {
public:
    struct Entry {
        ggml_type type;
        std::vector<int64_t> shape; // as PyTorch counts: the last one is the innermost
        const uint8_t *data;
        size_t count;
    };

    explicit Safetensors(const std::string &path) {
        const int file = open(path.c_str(), O_RDONLY | O_CLOEXEC);
        if (file < 0) fail("a downloaded file is missing");
        struct stat info {};
        if (fstat(file, &info) == 0) size_ = static_cast<size_t>(info.st_size);
        void *mapped = size_ > 8 ? mmap(nullptr, size_, PROT_READ, MAP_PRIVATE, file, 0) : MAP_FAILED;
        close(file);
        if (mapped == MAP_FAILED) fail("a downloaded file cannot be read");
        base_ = static_cast<const uint8_t *>(mapped);
        uint64_t header = 0;
        std::memcpy(&header, base_, sizeof(header));
        if (header > size_ - 8) damaged();
        list_ = Json::parse(base_ + 8, base_ + 8 + header, nullptr, /*allow_exceptions=*/false);
        if (!list_.is_object()) damaged();
        start_ = 8 + static_cast<size_t>(header);
    }

    ~Safetensors() {
        if (base_) munmap(const_cast<uint8_t *>(base_), size_);
    }

    Safetensors(const Safetensors &) = delete;
    Safetensors &operator=(const Safetensors &) = delete;

    std::vector<std::string> names() const {
        std::vector<std::string> out;
        for (const auto &[name, value] : list_.items()) {
            if (name != "__metadata__") out.push_back(name);
        }
        return out;
    }

    Entry at(const std::string &name) const {
        const auto found = list_.find(name);
        if (found == list_.end()) damaged();
        Entry out{};
        const std::string type = found->at("dtype").get<std::string>();
        if (type == "F16") {
            out.type = GGML_TYPE_F16;
        } else if (type == "F32") {
            out.type = GGML_TYPE_F32;
        } else {
            fail("the picture model has a number format that is not known");
        }
        out.count = 1;
        for (const Json &n : found->at("shape")) {
            const auto length = n.get<int64_t>();
            if (length <= 0 || length > (1 << 24)) damaged();
            out.shape.push_back(length);
            out.count *= static_cast<size_t>(length);
            if (out.count > (size_t{1} << 32)) damaged();
        }
        const auto from = found->at("data_offsets").at(0).get<uint64_t>();
        const auto to = found->at("data_offsets").at(1).get<uint64_t>();
        if (from > to || to > size_ - start_ || to - from != out.count * ggml_type_size(out.type)) damaged();
        out.data = base_ + start_ + from;
        return out;
    }

    std::vector<float> floats(const Entry &entry) const {
        std::vector<float> out(entry.count);
        if (entry.type == GGML_TYPE_F32) {
            std::memcpy(out.data(), entry.data, entry.count * sizeof(float));
        } else {
            std::vector<ggml_fp16_t> half(entry.count); // the file does not promise that they are aligned
            std::memcpy(half.data(), entry.data, entry.count * sizeof(ggml_fp16_t));
            ggml_fp16_to_fp32_row(half.data(), out.data(), static_cast<int64_t>(entry.count));
        }
        return out;
    }

private:
    [[noreturn]] static void damaged() { fail("a downloaded file is damaged"); }

    const uint8_t *base_ = nullptr;
    size_t size_ = 0;
    size_t start_ = 0;
    Json list_;
};

// Collects names and shapes first and writes the numbers one tensor at a time, so little memory is needed.
class Writer {
public:
    Writer() : gguf_(gguf_init_empty(), gguf_free) {
        // Names and shapes only. Room for more tensors than any of the models has.
        ctx_.reset(ggml_init({ggml_tensor_overhead() * 2048, nullptr, /*no_alloc=*/true}));
    }

    gguf_context *facts() { return gguf_.get(); }

    using Fill = std::function<std::vector<float>()>;

    // `shape` as PyTorch counts. ggml counts the other way round, over the same numbers.
    void add(const std::string &name, std::vector<int64_t> shape, ggml_type type, Fill fill) {
        std::reverse(shape.begin(), shape.end());
        if (shape.empty() || shape.size() > GGML_MAX_DIMS) fail("the picture model has a shape that is not known");
        ggml_tensor *tensor = ggml_new_tensor(ctx_.get(), type, static_cast<int>(shape.size()), shape.data());
        ggml_set_name(tensor, name.c_str());
        gguf_add_tensor(gguf_.get(), tensor);
        parts_.push_back({tensor, std::move(fill)});
    }

    void write(const std::string &path) {
        std::unique_ptr<FILE, int (*)(FILE *)> file(std::fopen(path.c_str(), "wb"), std::fclose);
        if (!file || !gguf_write_to_file_ptr(gguf_.get(), file.get(), /*only_meta=*/true)) storage_full();
        const size_t alignment = gguf_get_alignment(gguf_.get());
        const std::vector<uint8_t> zeros(alignment);
        std::vector<uint8_t> packed;
        for (const Part &part : parts_) {
            const std::vector<float> numbers = part.fill();
            const ggml_tensor *t = part.tensor;
            if (static_cast<int64_t>(numbers.size()) != ggml_nelements(t)) fail("a downloaded file is damaged");
            packed.resize(GGML_PAD(ggml_nbytes(t), alignment));
            std::fill(packed.begin() + static_cast<ptrdiff_t>(ggml_nbytes(t)), packed.end(), uint8_t{0});
            ggml_quantize_chunk(t->type, numbers.data(), packed.data(), 0, ggml_nelements(t) / t->ne[0], t->ne[0], nullptr);
            if (std::fwrite(packed.data(), 1, packed.size(), file.get()) != packed.size()) storage_full();
        }
        if (std::fflush(file.get()) != 0 || fsync(fileno(file.get())) != 0) storage_full();
    }

private:
    struct Part {
        ggml_tensor *tensor;
        Fill fill;
    };

    [[noreturn]] static void storage_full() { fail("the picture model could not be written, the storage may be full"); }

    std::unique_ptr<gguf_context, decltype(&gguf_free)> gguf_;
    std::unique_ptr<ggml_context, decltype(&ggml_free)> ctx_{nullptr, ggml_free};
    std::vector<Part> parts_;
};

std::vector<uint8_t> from_base64(const std::string &text) {
    std::vector<uint8_t> out;
    uint32_t bits = 0;
    int have = 0;
    for (const char c : text) {
        const char *letters = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        const char *at = c == '\0' ? nullptr : std::strchr(letters, c);
        if (at == nullptr) continue;
        bits = bits << 6 | static_cast<uint32_t>(at - letters);
        have += 6;
        if (have >= 8) {
            have -= 8;
            out.push_back(static_cast<uint8_t>(bits >> have));
        }
    }
    return out;
}

// The table that brings letters into the form the model was trained on. It can be one of several steps.
std::vector<uint8_t> letter_table(const Json &step) {
    if (!step.is_object()) return {};
    if (const auto table = step.find("precompiled_charsmap"); table != step.end() && table->is_string()) {
        return from_base64(table->get<std::string>());
    }
    if (const auto steps = step.find("normalizers"); steps != step.end() && steps->is_array()) {
        for (const Json &one : *steps) {
            if (auto table = letter_table(one); !table.empty()) return table;
        }
    }
    return {};
}

void add_letters(gguf_context *facts, const std::string &path, size_t rows) {
    std::ifstream file(path, std::ios::binary);
    const Json all = Json::parse(file, nullptr, /*allow_exceptions=*/false);
    if (!all.is_object()) fail("a downloaded file is damaged");
    const Json &model = all.at("model");
    const Json &vocab = model.at("vocab");
    if (model.at("type") != "Unigram" || !vocab.is_array() || vocab.size() > rows) fail("the picture model has a word list that is not known");

    // The numbers are llama.cpp's llama_token_attr as GGUF files store them: 1 normal, 2 unknown, 3 control, 5 unused, 6 byte.
    std::vector<std::string> texts;
    std::vector<float> scores;
    std::vector<int32_t> types;
    const auto unknown = model.value("unk_id", 2);
    for (const Json &entry : vocab) {
        const auto text = entry.at(0).get<std::string>();
        const bool mark = text == "<pad>" || text == "</s>" || text.starts_with("<extra_id_");
        types.push_back(static_cast<int>(texts.size()) == unknown ? 2 : mark ? 3 : 1);
        texts.push_back(text);
        scores.push_back(entry.at(1).get<float>());
    }
    while (texts.size() < rows) { // the model has a few rows that stand for nothing
        types.push_back(5);
        scores.push_back(-10000.0f);
        texts.push_back("[PAD" + std::to_string(texts.size()) + "]");
    }
    std::vector<const char *> pointers;
    for (const std::string &text : texts) pointers.push_back(text.c_str());
    gguf_set_val_str(facts, "tokenizer.ggml.model", "t5");
    gguf_set_val_str(facts, "tokenizer.ggml.pre", "default");
    gguf_set_arr_str(facts, "tokenizer.ggml.tokens", pointers.data(), pointers.size());
    gguf_set_arr_data(facts, "tokenizer.ggml.scores", GGUF_TYPE_FLOAT32, scores.data(), scores.size());
    gguf_set_arr_data(facts, "tokenizer.ggml.token_type", GGUF_TYPE_INT32, types.data(), types.size());
    gguf_set_val_bool(facts, "tokenizer.ggml.add_space_prefix", true);
    gguf_set_val_bool(facts, "tokenizer.ggml.remove_extra_whitespaces", true);
    gguf_set_val_bool(facts, "tokenizer.ggml.add_bos_token", false);
    gguf_set_val_bool(facts, "tokenizer.ggml.add_eos_token", true);
    gguf_set_val_u32(facts, "tokenizer.ggml.padding_token_id", 0);
    gguf_set_val_u32(facts, "tokenizer.ggml.eos_token_id", 1);
    gguf_set_val_u32(facts, "tokenizer.ggml.unknown_token_id", static_cast<uint32_t>(unknown));
    const Json normalizer = all.value("normalizer", Json());
    if (const auto table = letter_table(normalizer); !table.empty()) {
        gguf_set_arr_data(facts, "tokenizer.ggml.precompiled_charsmap", GGUF_TYPE_UINT8, table.data(), table.size());
    }
}

void write_words(const PictureDownload &from, const std::string &to) {
    const Safetensors file(from.words);
    Writer out;
    gguf_context *facts = out.facts();
    const auto rows = file.at("shared.weight").shape;
    const auto query = file.at("encoder.block.0.layer.0.SelfAttention.q.weight").shape;
    const auto bias = file.at("encoder.block.0.layer.0.SelfAttention.relative_attention_bias.weight").shape; // distances, heads
    const auto wide = file.at("encoder.block.0.layer.1.DenseReluDense.wi_0.weight").shape;
    if (rows.size() != 2 || query.size() != 2 || bias.size() != 2 || wide.size() != 2) fail("a downloaded file is damaged");

    uint32_t blocks = 0;
    const auto put = [&](const std::string &name, const std::string &source) {
        const auto entry = file.at(source);
        const bool large = entry.shape.size() == 2 && entry.shape[1] % 32 == 0;
        out.add(name, entry.shape, large ? GGML_TYPE_Q8_0 : GGML_TYPE_F32, [&file, entry] { return file.floats(entry); });
    };
    put("token_embd.weight", "shared.weight");
    const auto names = file.names();
    const auto has_block = [&](uint32_t i) {
        return std::find(names.begin(), names.end(), "encoder.block." + std::to_string(i) + ".layer.0.layer_norm.weight") != names.end();
    };
    for (; has_block(blocks); ++blocks) {
        const std::string source = "encoder.block." + std::to_string(blocks) + ".layer.";
        const std::string name = "enc.blk." + std::to_string(blocks) + ".";
        put(name + "attn_norm.weight", source + "0.layer_norm.weight");
        for (const char *part : {"q", "k", "v", "o"}) put(name + "attn_" + part + ".weight", source + "0.SelfAttention." + part + ".weight");
        if (blocks == 0) put(name + "attn_rel_b.weight", source + "0.SelfAttention.relative_attention_bias.weight");
        put(name + "ffn_norm.weight", source + "1.layer_norm.weight");
        put(name + "ffn_gate.weight", source + "1.DenseReluDense.wi_0.weight");
        put(name + "ffn_up.weight", source + "1.DenseReluDense.wi_1.weight");
        put(name + "ffn_down.weight", source + "1.DenseReluDense.wo.weight");
    }
    put("enc.output_norm.weight", "encoder.final_layer_norm.weight");

    const auto heads = static_cast<uint32_t>(bias[1]);
    const auto set = [&](const char *key, uint32_t value) { gguf_set_val_u32(facts, (std::string("t5encoder.") + key).c_str(), value); };
    gguf_set_val_str(facts, "general.architecture", "t5encoder");
    gguf_set_val_u32(facts, "general.quantization_version", GGML_QNT_VERSION);
    set("context_length", 512);
    set("embedding_length", static_cast<uint32_t>(rows[1]));
    set("feed_forward_length", static_cast<uint32_t>(wide[0]));
    set("block_count", blocks);
    set("attention.head_count", heads);
    set("attention.key_length", static_cast<uint32_t>(query[0]) / heads);
    set("attention.value_length", static_cast<uint32_t>(query[0]) / heads);
    set("attention.relative_buckets_count", static_cast<uint32_t>(bias[0]));
    gguf_set_val_f32(facts, "t5encoder.attention.layer_norm_epsilon", 1e-6f);
    gguf_set_val_f32(facts, "t5encoder.attention.layer_norm_rms_epsilon", 1e-6f);
    add_letters(facts, from.letters, static_cast<size_t>(rows[0]));
    out.write(to);
}

void write_painter(const PictureDownload &from, const std::string &to) {
    const Safetensors painter(from.painter), checker(from.checker);
    Writer out;
    gguf_set_val_str(out.facts(), "general.architecture", "coco-pictures");
    gguf_set_val_u32(out.facts(), "general.quantization_version", GGML_QNT_VERSION);
    gguf_set_val_u32(out.facts(), kPictureFormatKey, kPictureFormat);

    const auto add_all = [&](const Safetensors &file, const std::string &cut, const std::string &prefix, bool pack) {
        for (const std::string &source : file.names()) {
            if (!source.starts_with(cut)) fail("the picture model is not the one that was expected");
            auto entry = file.at(source);
            std::string name = prefix + source.substr(cut.size());
            if (entry.shape.size() == 4) { // a filter that never overlaps is a matrix over whole tiles
                entry.shape = {entry.shape[0], entry.shape[1] * entry.shape[2] * entry.shape[3]};
            }
            if (name.size() >= GGML_MAX_NAME) fail("the picture model is not the one that was expected");
            // What the four steps spend their time in goes to eight bits. The small rest stays exact.
            const bool large = pack && name.find("blocks.") != std::string::npos && entry.shape.size() == 2;
            out.add(name, entry.shape, large ? GGML_TYPE_Q8_0 : GGML_TYPE_F32, [&file, entry] { return file.floats(entry); });
        }
    };
    add_all(painter, "model.net.", "net.", true);
    add_all(checker, "", "check.", false);
    out.write(to);
}

} // namespace

bool build_picture_files(const PictureDownload &from, const PictureFiles &to, std::string *why) {
    const std::string words = to.words + ".part", painter = to.painter + ".part";
    try {
        write_words(from, words);
        write_painter(from, painter);
        if (std::rename(words.c_str(), to.words.c_str()) == 0 && std::rename(painter.c_str(), to.painter.c_str()) == 0) return true;
        *why = "the picture model could not be stored";
    } catch (const std::exception &e) { // also what the JSON reader throws for a list that is not as expected
        *why = e.what();
    }
    for (const std::string &path : {words, painter, to.words, to.painter}) std::remove(path.c_str());
    return false;
}

} // namespace elvyn
