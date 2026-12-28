// Lets the real voice speak and measures how long that takes. Run with scripts/check_mode_models.sh, on a computer and
// not on a phone. With a folder as second argument it also keeps what was said, as WAV files.
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <string>
#include <thread>
#include <vector>

#include "elvyn_cpu.h"
#include "elvyn_voice.h"

namespace {

void write_wav(const std::string &path, const std::vector<float> &sound, int32_t rate) {
    std::ofstream out(path, std::ios::binary);
    const auto number = [&](uint32_t v, int bytes) { for (int i = 0; i < bytes; ++i) out.put(static_cast<char>(v >> (8 * i))); };
    const auto size = static_cast<uint32_t>(sound.size() * 2);
    out << "RIFF"; number(36 + size, 4); out << "WAVEfmt "; number(16, 4); number(1, 2); number(1, 2);
    number(rate, 4); number(rate * 2, 4); number(2, 2); number(16, 2); out << "data"; number(size, 4);
    for (const float v : sound) number(static_cast<uint16_t>(static_cast<int16_t>(std::lround(std::clamp(v, -1.0f, 1.0f) * 32767.0f))), 2);
}

double loudness(const std::vector<float> &sound) {
    double sum = 0.0;
    for (const float v : sound) sum += static_cast<double>(v) * v;
    return sound.empty() ? 0.0 : std::sqrt(sum / static_cast<double>(sound.size()));
}

} // namespace

int main(int argc, char **argv) {
    if (argc < 2) return 2;
    if (elvyn::can_use_fast_cpu()) elvyn::use_fast_cpu(ELVYN_FAST_LIBRARY);
    bool good = true;
    const auto expect = [&](bool ok, const char *what) { if (!ok) { std::printf("FAIL: %s\n", what); good = false; } };
    struct Line { const char *name, *language, *text; double least, most; };
    const std::vector<Line> lines = {
        {"english", "en", "Good morning! I checked your calendar, and the only thing today is lunch with Priya at one.", 4.0, 9.0},
        {"hindi", "hi", "नमस्ते, आज आपका सिर्फ एक काम है। क्या मैं प्रिया को संदेश लिख दूँ?", 3.0, 9.0},
        {"short", "en", "Done.", 0.3, 2.5},
    };
    for (const int threads : {2, 4}) {
        elvyn::VoiceModel model;
        const auto begun = std::chrono::steady_clock::now();
        if (!model.load(argv[1], threads)) {
            std::printf("FAIL: the voice does not load\n");
            return 1;
        }
        std::printf("%d threads, loaded in %.2f s\n", threads, std::chrono::duration<double>(std::chrono::steady_clock::now() - begun).count());
        for (const int steps : {4, 5, 6, 8}) for (const Line &line : lines) {
            elvyn::VoiceModel::How how;
            how.voice = "F3";
            how.language = line.language;
            how.steps = steps;
            const auto start = std::chrono::steady_clock::now();
            const std::vector<float> sound = model.say(line.text, how);
            const double took = std::chrono::duration<double>(std::chrono::steady_clock::now() - start).count();
            const double length = static_cast<double>(sound.size()) / model.sample_rate();
            const double loud = loudness(sound);
            std::printf("  %-8s %d steps: %.2f s of sound in %.2f s (%.2f), loudness %.3f\n", line.name, steps, length, took, took / length, loud);
            expect(length > line.least && length < line.most, "a sentence is far too short or long");
            expect(loud > 0.01 && loud < 0.4, "it is silent or far too loud");
            if (argc > 2 && threads == 4) write_wav(std::string(argv[2]) + "/" + line.name + "-" + std::to_string(steps) + ".wav", sound, model.sample_rate());
        }
        // Stop has to work in the middle of a sentence.
        std::thread([&] { std::this_thread::sleep_for(std::chrono::milliseconds(100)); model.stop(); }).join();
        expect(model.say(lines[0].text, {}).empty(), "a stopped voice goes on");
        model.resume();
        expect(!model.say("Yes.", {}).empty(), "a voice does not speak again after a stop");
        elvyn::VoiceModel::How nobody;
        nobody.voice = "nobody";
        expect(model.say("Yes.", nobody).empty(), "a voice that is not in the file speaks");
    }
    elvyn::VoiceModel other;
    expect(!other.load(argv[0], 2), "a file that is no voice loads");
    std::printf(good ? "PASS\n" : "FAILED\n");
    return good ? 0 : 1;
}
