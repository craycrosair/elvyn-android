// Loads the real model for search by meaning and checks that it finds the right note for questions that share no word
// with it, across languages. Run with scripts/check_mode_models.sh, on a computer and not on a phone.
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <string>
#include <vector>

#include "elvyn_cpu.h"
#include "elvyn_meaning.h"

namespace {

float likeness(const std::vector<int8_t> &a, const std::vector<int8_t> &b) {
    float dot = 0, aa = 0, bb = 0;
    for (size_t i = 0; i < a.size() && i < b.size(); ++i) {
        dot += static_cast<float>(a[i]) * b[i];
        aa += static_cast<float>(a[i]) * a[i];
        bb += static_cast<float>(b[i]) * b[i];
    }
    return dot / std::sqrt(aa * bb);
}

} // namespace

int main(int argc, char **argv) {
    if (argc != 2) return 2;
    if (elvyn::can_use_fast_cpu()) elvyn::use_fast_cpu(ELVYN_FAST_LIBRARY);
    llama_backend_init();
    elvyn::MeaningModel model;
    if (!model.load(argv[1], 4)) {
        std::printf("FAIL: the search model does not load\n");
        return 1;
    }
    const std::vector<std::string> notes = {
        "The rent is due on the fifth of every month.",
        "My sister Anita lives in Pune and works as a nurse.",
        "The router password is written on the blue card.",
        "Boil the rice for twelve minutes and add salt.",
        "nmap -sV scans a host for service versions.",
        "The dog has an appointment with the vet on Friday.",
        "വാടക എല്ലാ മാസവും അഞ്ചാം തീയതി കൊടുക്കണം.",
        "मेरी बहन पुणे में नर्स है।",
    };
    struct Question { std::string text; std::vector<size_t> right; };
    const std::vector<Question> questions = {
        {"when do I have to pay my landlord", {0, 6}}, {"who in my family works in a hospital", {1, 7}},
        {"how long do I cook it", {3}},                {"find open ports", {4}},
        {"pet doctor", {5}},                           {"वाई-फाई का पासवर्ड कहाँ है", {2}},
        {"എന്റെ സഹോദരി എവിടെ താമസിക്കുന്നു", {1, 7}},
    };
    std::vector<std::vector<int8_t>> known;
    for (const auto &note : notes) known.push_back(model.of(note));
    size_t right = 0;
    for (const auto &q : questions) {
        const auto asked = model.of(q.text);
        size_t best = 0;
        for (size_t i = 0; i < notes.size(); ++i) if (likeness(asked, known[i]) > likeness(asked, known[best])) best = i;
        const bool ok = std::find(q.right.begin(), q.right.end(), best) != q.right.end();
        right += ok ? 1 : 0;
        std::printf("%s %.2f  %s -> %s\n", ok ? "ok  " : "MISS", likeness(asked, known[best]), q.text.c_str(), notes[best].c_str());
    }
    std::string longer;
    for (int i = 0; i < 400; ++i) longer += "The quick brown fox jumps over the lazy dog. ";
    const auto start = std::chrono::steady_clock::now();
    const bool long_text = !model.of(longer).empty();
    const std::chrono::duration<double, std::milli> ms = std::chrono::steady_clock::now() - start;
    std::printf("%zu dimensions, the longest text takes %.0f ms\n", known[0].size(), ms.count());
    if (right != questions.size() || !long_text) {
        std::printf("FAIL: %zu of %zu questions\n", right, questions.size());
        return 1;
    }
    std::printf("PASS\n");
    return 0;
}
