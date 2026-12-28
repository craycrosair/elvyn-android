// Makes pictures with the real model, the way a phone does it, and says how long it took and how much memory it needed.
// Run with scripts/check_picture_model.sh, on a computer and not on a phone.
//   elvyn_picture_check FOLDER [REQUESTS OUTPUT]
// FOLDER holds words.safetensors, tokenizer.json, painter.safetensors and checker.safetensors. REQUESTS is a text file
// with one request in each line; the pictures go to OUTPUT as 0.ppm, 1.ppm and so on.
#include <cmath>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <string>
#include <thread>
#include <vector>

#include <sys/resource.h>

#include "elvyn_cpu.h"
#include "elvyn_picture_files.h"
#include "elvyn_pictures.h"
#include "llama.h"

namespace fs = std::filesystem;

namespace {

long peak_mb() {
    rusage usage{};
    getrusage(RUSAGE_SELF, &usage);
    return usage.ru_maxrss / 1024;
}

// How much a point says about the one beside it. Near 1 for a picture, near 0 for noise.
double smoothness(const std::vector<uint8_t> &rgb) {
    double mean = 0;
    for (const uint8_t v : rgb) mean += v;
    mean /= static_cast<double>(rgb.size());
    double with = 0, all = 0;
    for (size_t i = 3; i < rgb.size(); ++i) {
        with += (rgb[i] - mean) * (rgb[i - 3] - mean);
        all += (rgb[i] - mean) * (rgb[i] - mean);
    }
    return all > 0 ? with / all : 0;
}

} // namespace

int main(int argc, char **argv) {
    if (argc != 2 && argc != 4) return 2;
    std::setvbuf(stdout, nullptr, _IOLBF, 0);
    const bool fast = elvyn::can_use_fast_cpu() && elvyn::use_fast_cpu(ELVYN_FAST_LIBRARY);
    std::printf("faster maths: %s, KleidiAI: %s\n", fast ? "yes" : "no", elvyn::kleidiai_in_use() ? "yes" : "no");
    llama_backend_init();
    const fs::path dir = argv[1];
    elvyn::PictureOrder order;
    order.words_file = dir / "words.gguf";
    order.painter_file = dir / "painter.gguf";
    std::string why;
    if (!fs::exists(order.painter_file)) {
        const elvyn::PictureDownload down = {dir / "words.safetensors", dir / "tokenizer.json", dir / "painter.safetensors", dir / "checker.safetensors"};
        if (!elvyn::build_picture_files(down, {order.words_file, order.painter_file}, &why)) {
            std::printf("FAIL: %s\n", why.c_str());
            return 1;
        }
        std::printf("the phone's files: %ju and %ju bytes, made with at most %ld MB\n", static_cast<uintmax_t>(fs::file_size(order.words_file)),
                    static_cast<uintmax_t>(fs::file_size(order.painter_file)), peak_mb());
    }
    order.cores.total = static_cast<int32_t>(std::thread::hardware_concurrency());
    order.max_threads = order.cores.total;

    // As the tokenizer of the model's makers does it.
    order.text = "a portrait photo of a smiling old man with a white beard, soft light";
    elvyn::pictures::Text text;
    const std::vector<int32_t> expected = {
        #include "elvyn_picture_check_tokens.inc"
    };
    if (!elvyn::pictures::read_text(order, &text, &why) || text.tokens != expected) {
        std::printf("FAIL: the request is not split into the right words %s:", why.c_str());
        for (const int32_t token : text.tokens) std::printf(" %d", token);
        std::printf("\n");
        return 1;
    }

    std::vector<std::string> requests = {"a photo of a red fox sitting in fresh snow, morning light"};
    if (argc == 4) {
        requests.clear();
        std::ifstream in(argv[2]);
        for (std::string line; std::getline(in, line);) if (!line.empty()) requests.push_back(line);
        fs::create_directories(argv[3]);
    }
    bool ok = !requests.empty();
    for (size_t i = 0; i < requests.size(); ++i) {
        order.text = requests[i];
        order.seed = i;
        const elvyn::Picture picture = elvyn::make_picture(order);
        const double smooth = picture.rgb.empty() ? 0.0 : smoothness(picture.rgb);
        std::printf("%zu: %.1f seconds, %d words, %s threads, at most %ld MB, unfit %.3f, smooth %.3f, %s%s | %s\n", i, picture.seconds,
                    picture.text_tokens, picture.setup.c_str(), peak_mb(), picture.unfit, smooth,
                    picture.end == elvyn::PictureEnd::kDone ? "done" : "NOT DONE ", picture.why.c_str(), requests[i].c_str());
        ok = ok && picture.end == elvyn::PictureEnd::kDone && smooth > 0.8;
        if (argc == 4 && !picture.rgb.empty()) {
            std::ofstream out(fs::path(argv[3]) / (std::to_string(i) + ".ppm"), std::ios::binary);
            out << "P6\n" << elvyn::kPictureSide << " " << elvyn::kPictureSide << "\n255\n";
            out.write(reinterpret_cast<const char *>(picture.rgb.data()), static_cast<std::streamsize>(picture.rgb.size()));
        }
    }
    std::printf("%s\n", ok ? "PASS" : "FAIL");
    return ok ? 0 : 1;
}
