// The whole way of a picture with a tiny model of made-up numbers: what is downloaded, what the phone keeps of it, the
// picture and the look at it. The expected numbers were computed with PyTorch by scripts/picture_reference.py from the
// files that `elvyn_pictures_test --write FOLDER` leaves behind.
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <functional>
#include <map>
#include <string>
#include <vector>

#include "elvyn_cores.h"
#include "elvyn_picture_files.h"
#include "elvyn_pictures.h"

namespace fs = std::filesystem;

namespace {

int failures = 0;

void check(bool ok, const std::string &name, const std::string &detail = "") {
    std::printf("%s: %s%s%s\n", ok ? "PASS" : "FAIL", name.c_str(), detail.empty() ? "" : " | ", detail.c_str());
    if (!ok) ++failures;
}

using Shapes = std::vector<std::pair<std::string, std::vector<int64_t>>>;

// Numbers that look random and are the same everywhere.
void write_safetensors(const fs::path &path, const Shapes &shapes, uint32_t seed, float size) {
    std::string header = "{";
    std::vector<float> numbers;
    for (const auto &[name, shape] : shapes) {
        const size_t from = numbers.size() * 4;
        size_t count = 1;
        std::string list;
        for (const int64_t n : shape) {
            count *= static_cast<size_t>(n);
            list += (list.empty() ? "" : ",") + std::to_string(n);
        }
        const bool scale = name.find("norm") != std::string::npos && name.find("bias") == std::string::npos;
        for (size_t i = 0; i < count; ++i) {
            seed = seed * 1664525u + 1013904223u;
            const float value = (static_cast<float>(seed >> 8) / 8388608.0f - 1.0f) * size;
            numbers.push_back(scale ? 1.0f + value : value);
        }
        header += (header.size() > 1 ? "," : "") + ("\"" + name + "\":{\"dtype\":\"F32\",\"shape\":[" + list + "],\"data_offsets\":[") +
                  std::to_string(from) + "," + std::to_string(numbers.size() * 4) + "]}";
    }
    header += "}";
    const uint64_t length = header.size();
    std::ofstream out(path, std::ios::binary);
    out.write(reinterpret_cast<const char *>(&length), 8);
    out << header;
    out.write(reinterpret_cast<const char *>(numbers.data()), static_cast<std::streamsize>(numbers.size() * 4));
}

Shapes words() {
    Shapes s = {{"shared.weight", {48, 64}}, {"encoder.final_layer_norm.weight", {64}}};
    for (int i = 0; i < 2; ++i) {
        const std::string block = "encoder.block." + std::to_string(i) + ".layer.";
        for (const char *part : {"q", "k", "v"}) s.push_back({block + "0.SelfAttention." + part + ".weight", {32, 64}});
        s.push_back({block + "0.SelfAttention.o.weight", {64, 32}});
        if (i == 0) s.push_back({block + "0.SelfAttention.relative_attention_bias.weight", {32, 2}});
        s.push_back({block + "0.layer_norm.weight", {64}});
        s.push_back({block + "1.layer_norm.weight", {64}});
        s.push_back({block + "1.DenseReluDense.wi_0.weight", {128, 64}});
        s.push_back({block + "1.DenseReluDense.wi_1.weight", {128, 64}});
        s.push_back({block + "1.DenseReluDense.wo.weight", {64, 128}});
    }
    return s;
}

Shapes painter() {
    constexpr int64_t d = 128, wide = 256;
    Shapes s;
    const auto matrix = [&](const std::string &name, int64_t in, int64_t out, bool bias) {
        s.push_back({"model.net." + name + ".weight", {out, in}});
        if (bias) s.push_back({"model.net." + name + ".bias", {out}});
    };
    const auto part = [&](const std::string &block, const std::string &attention, const std::string &mlp) {
        matrix(block + attention + "qkv", d, 3 * d, true);
        matrix(block + attention + "attn_proj", d, d, true);
        matrix(block + mlp + ".w1", d, wide, false);
        matrix(block + mlp + ".w3", d, wide, false);
        matrix(block + mlp + ".w2", wide, d, false);
    };
    const auto norms = [&](const std::string &block, std::initializer_list<const char *> names) {
        for (const char *name : names) s.push_back({"model.net." + block + name + ".weight", {std::strlen(name) == 6 && name[1] == '_' ? 64 : d}});
    };
    s.push_back({"model.net.img_embedder.proj1.weight", {32, 3, 16, 16}});
    s.push_back({"model.net.img_embedder.proj2.weight", {d, 32, 1, 1}});
    s.push_back({"model.net.img_embedder.proj2.bias", {d}});
    matrix("txt_embedder", 64, d, false);
    matrix("pooled_embedder", 64, d, false);
    matrix("aux_pooled_embedder", 64, d, false);
    s.push_back({"model.net.text_mask_embedding", {1, 1, d}});
    s.push_back({"model.net.pooled_mask_embedding", {1, d}});
    for (const char *name : {"t", "h", "omega", "t_min", "t_max"}) {
        matrix(std::string(name) + "_embedder.mlp.0", 256, d, true);
        matrix(std::string(name) + "_embedder.mlp.2", d, d, true);
    }
    const std::pair<const char *, int64_t> facts[] = {{"context", 8}, {"time", 4}, {"omega", 4}, {"t_min", 2}, {"t_max", 2}};
    for (const auto &[name, rows] : facts) s.push_back({"model.net." + std::string(name) + "_tokens", {1, rows, d}});
    part("txt_preamble_blocks.0.", "", "mlp");
    norms("txt_preamble_blocks.0.", {"norm1", "norm2", "q_norm", "k_norm"});
    for (int i = 0; i < 2; ++i) {
        const std::string block = "double_blocks." + std::to_string(i) + ".";
        part(block, "img_", "img_mlp");
        part(block, "txt_", "txt_mlp");
        norms(block, {"img_norm1", "img_norm2", "txt_norm1", "txt_norm2", "q_norm", "k_norm"});
    }
    matrix("final_layer.linear", d, 768, true);
    norms("final_layer.", {"norm_final"});
    return s;
}

Shapes checker() {
    Shapes s = {{"cls_token", {1, 1, 64}}, {"pos_embed", {1, 577, 64}}, {"patch_embed.proj.weight", {64, 3, 16, 16}}, {"patch_embed.proj.bias", {64}},
                {"norm.weight", {64}}, {"norm.bias", {64}}, {"head.weight", {2, 64}}, {"head.bias", {2}}};
    for (int i = 0; i < 2; ++i) {
        const std::string block = "blocks." + std::to_string(i) + ".";
        for (const char *name : {"norm1", "norm2"}) {
            s.push_back({block + name + ".weight", {64}});
            s.push_back({block + name + ".bias", {64}});
        }
        const std::tuple<const char *, int64_t, int64_t> parts[] = {{"attn.qkv", 64, 192}, {"attn.proj", 64, 64}, {"mlp.fc1", 64, 128}, {"mlp.fc2", 128, 64}};
        for (const auto &[name, in, out] : parts) {
            s.push_back({block + name + ".weight", {out, in}});
            s.push_back({block + name + ".bias", {out}});
        }
    }
    return s;
}

void write_letters(const fs::path &path) {
    std::ofstream out(path);
    out << R"({"normalizer":null,"model":{"type":"Unigram","unk_id":2,"vocab":[["<pad>",0.0],["</s>",0.0],["<unk>",0.0],["▁a",-2.0],["▁red",-3.0],["▁fox",-3.5],["▁",-4.0])";
    for (char c = 'a'; c <= 'z'; ++c) out << ",[\"" << c << "\",-" << 5 + (c - 'a') % 3 << ".0]";
    out << "]}}";
}

double likeness(const std::vector<float> &a, const std::vector<float> &b) {
    double dot = 0, aa = 0, bb = 0;
    for (size_t i = 0; i < a.size() && i < b.size(); ++i) {
        dot += double(a[i]) * b[i];
        aa += double(a[i]) * a[i];
        bb += double(b[i]) * b[i];
    }
    return dot / std::sqrt(aa * bb);
}

bool near(float a, float b, float by) { return std::fabs(a - b) <= by; }

} // namespace

int main(int argc, char **argv) {
    const bool keep = argc == 3 && std::string(argv[1]) == "--write";
    const fs::path dir = keep ? fs::path(argv[2]) : fs::temp_directory_path() / ("elvyn_pictures_test_" + std::to_string(std::rand()));
    fs::create_directories(dir);
    llama_backend_init();
    const elvyn::PictureDownload down = {dir / "words.safetensors", dir / "tokenizer.json", dir / "painter.safetensors", dir / "checker.safetensors"};
    const elvyn::PictureFiles files = {dir / "words.gguf", dir / "painter.gguf"};
    write_safetensors(down.words, words(), 1, 0.4f);
    write_letters(down.letters);
    write_safetensors(down.painter, painter(), 2, 0.12f);
    write_safetensors(down.checker, checker(), 3, 0.15f);

    std::string why;
    check(elvyn::build_picture_files(down, files, &why), "the downloaded files become the phone's files", why);

    elvyn::PictureOrder order;
    order.words_file = files.words;
    order.painter_file = files.painter;
    order.text = "a red fox";
    order.seed = 7;
    order.cores.total = 4;
    order.max_threads = 4;
    int32_t steps = 0, last = -1, all = 0;
    bool forwards = true;
    order.progress = [&](int32_t done, int32_t of) {
        forwards = forwards && done > last;
        last = done;
        all = of;
        ++steps;
    };

    elvyn::pictures::Text text;
    check(elvyn::pictures::read_text(order, &text, &why), "the request is read", why);
    check(text.tokens == std::vector<int32_t>{3, 4, 5, 1}, "its words are found, with the mark that ends it", std::to_string(text.tokens.size()));

    std::vector<float> points = elvyn::pictures::noise(order.seed);
    if (keep) std::ofstream(dir / "noise.bin", std::ios::binary).write(reinterpret_cast<const char *>(points.data()), static_cast<std::streamsize>(points.size() * 4));
    const std::vector<float> before = points;
    {
        elvyn::pictures::Painter painter(order);
        painter.load();
        check(painter.paint(text, points) == elvyn::PictureEnd::kDone, "it paints");
        check(forwards && last == all && steps == all + 1, "progress goes from nothing to all, one step at a time", std::to_string(last) + " of " + std::to_string(all));
        std::vector<uint8_t> stripes(512 * 512 * 3);
        for (size_t i = 0; i < stripes.size(); ++i) stripes[i] = static_cast<uint8_t>((i / 7 + i / 1536 * 3) % 256);
        const float unfit = painter.unfit(stripes);
        const std::vector<float> small = elvyn::pictures::shrink(stripes, 512, 384);
        if (keep) {
            std::ofstream(dir / "points.bin", std::ios::binary).write(reinterpret_cast<const char *>(points.data()), static_cast<std::streamsize>(points.size() * 4));
            std::ofstream(dir / "rows.bin", std::ios::binary).write(reinterpret_cast<const char *>(text.rows.data()), static_cast<std::streamsize>(text.rows.size() * 4));
            std::ofstream(dir / "small.bin", std::ios::binary).write(reinterpret_cast<const char *>(small.data()), static_cast<std::streamsize>(small.size() * 4));
            std::printf("unfit %.6f\n", unfit);
            return 0;
        }
        #include "elvyn_pictures_expected.inc"
        // Not exactly the same, because the phone's files keep eight bits of each number.
        std::vector<float> read;
        for (size_t i = 0; i < std::size(kRows); ++i) read.push_back(text.rows[i * 11]);
        const double same = likeness(read, {std::begin(kRows), std::end(kRows)});
        check(same > 0.998, "the request reads as in PyTorch", std::to_string(same));
        std::vector<float> some, wanted(std::begin(kPoints), std::end(kPoints));
        for (size_t i = 0; i < std::size(kPoints); ++i) some.push_back(points[i * 12289]);
        check(likeness(some, wanted) > 0.9995, "the picture is the one that PyTorch makes", std::to_string(likeness(some, wanted)));
        check(near(unfit, kUnfit, 0.01f), "the look at a picture says what PyTorch says", std::to_string(unfit));
    }
    check(likeness(points, before) < 0.9, "nothing of the noise is left as it was", std::to_string(likeness(points, before)));

    // The same seed makes the same picture, however many cores work on it.
    order.progress = nullptr;
    order.max_threads = 1;
    std::vector<float> again = elvyn::pictures::noise(order.seed);
    {
        elvyn::pictures::Painter painter(order);
        painter.load();
        painter.paint(text, again);
    }
    check(likeness(points, again) > 0.999999, "one core makes the same picture as four", std::to_string(likeness(points, again)));

    // Stopping and heat end it between two steps, and nothing is handed out.
    int32_t asked = 0;
    order.stopped = [&] { return ++asked > 5; };
    elvyn::Picture picture = elvyn::make_picture(order);
    check(picture.end == elvyn::PictureEnd::kStopped && picture.rgb.empty() && asked == 6, "a Stop is heard at the next step", std::to_string(asked));
    order.stopped = nullptr;
    order.heat = [] { return int32_t{elvyn::kHeatCritical}; };
    picture = elvyn::make_picture(order);
    check(picture.end == elvyn::PictureEnd::kTooHot && picture.rgb.empty(), "a phone that is too hot stops");
    order.heat = nullptr;

    // The made-up checker answers something. Whatever it is, an unfit picture never comes out.
    picture = elvyn::make_picture(order);
    const bool fits = picture.unfit < elvyn::kUnfitFrom;
    check(picture.end == (fits ? elvyn::PictureEnd::kDone : elvyn::PictureEnd::kNotFitting) && picture.rgb.empty() == !fits,
          "only a picture that fits comes out", std::to_string(picture.unfit));

    // Bad files are refused, and what was there before the attempt does not pass for a model.
    const auto size = fs::file_size(down.painter);
    fs::resize_file(down.painter, size - 1000);
    check(!elvyn::build_picture_files(down, files, &why) && !fs::exists(files.painter) && !fs::exists(files.words), "a download that broke off is refused", why);
    write_safetensors(down.painter, checker(), 2, 0.1f);
    check(!elvyn::build_picture_files(down, files, &why), "another model is refused", why);
    std::ofstream(down.painter, std::ios::binary) << std::string(64, '\xff');
    check(!elvyn::build_picture_files(down, files, &why), "something that is no model is refused", why);
    Shapes narrow = painter();
    for (auto &[name, shape] : narrow) if (name == "model.net.double_blocks.1.txt_mlp.w1.weight") shape = {256, 96};
    write_safetensors(down.painter, narrow, 2, 0.1f);
    check(elvyn::build_picture_files(down, files, &why), "a model with one part of another size can be written", why);
    picture = elvyn::make_picture(order);
    check(picture.end == elvyn::PictureEnd::kFailed && !picture.why.empty(), "but it is never computed", picture.why);
    order.painter_file = dir / "nothing.gguf";
    picture = elvyn::make_picture(order);
    check(picture.end == elvyn::PictureEnd::kFailed, "a missing file fails with a reason", picture.why);

    fs::remove_all(dir);
    std::printf("%s\n", failures == 0 ? "ALL PASS" : "FAILED");
    return failures == 0 ? 0 : 1;
}
