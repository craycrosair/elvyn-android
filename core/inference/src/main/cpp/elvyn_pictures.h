#pragma once

#include <cstdint>
#include <functional>
#include <string>
#include <vector>

#include "elvyn_core_pools.h"

// Makes a picture from a sentence, on this phone, with MiniT2I: a small model that turns noise into a picture of
// 512 x 512 points in four steps. It is described in docs/PICTURES.md. The files come from elvyn_picture_files.h.
// Free of JNI and Android calls: tested on the host in core/inference/src/test/cpp.
namespace elvyn {

inline constexpr int32_t kPictureSide = 512;

struct PictureOrder {
    std::string words_file;
    std::string painter_file;
    std::string text;
    uint64_t seed = 0;
    CoreLayout cores;
    int32_t max_threads = 4;

    std::function<void(int32_t done, int32_t all)> progress; // about eighty times, from the calling thread
    std::function<bool()> stopped;                           // asked before each of those
    std::function<int32_t()> heat;                           // one of elvyn::Heat
};

enum class PictureEnd { kDone, kStopped, kFailed, kTooHot, kNotFitting };

struct Picture {
    PictureEnd end = PictureEnd::kFailed;
    std::string why;           // for kFailed
    std::vector<uint8_t> rgb;  // kPictureSide * kPictureSide * 3 bytes, only for kDone
    float unfit = 0.0f;        // how sure the checker is that this must not be shown, 0 to 1
    double seconds = 0.0;
    int32_t text_tokens = 0;
    std::string setup;         // which cores did the work in the end
};

// Loads what it needs, makes the picture, looks at it and frees everything again. Blocks for as long as that takes.
// One at a time.
Picture make_picture(const PictureOrder &order);

// From here on the checker counts a picture as unfit.
inline constexpr float kUnfitFrom = 0.4f;

// The single steps, for the checks in core/inference/src/test/cpp.
namespace pictures {

struct Text {
    std::vector<int32_t> tokens;
    std::vector<float> rows; // one row for each token
    int32_t width = 0;
};
bool read_text(const PictureOrder &order, Text *out, std::string *why);

class Painter {
public:
    explicit Painter(const PictureOrder &order);
    ~Painter();
    Painter(const Painter &) = delete;
    Painter &operator=(const Painter &) = delete;

    // Throws std::runtime_error, also for a file of another kind. PictureEnd says whether it went to the end.
    void load();
    PictureEnd paint(const Text &text, std::vector<float> &points); // noise in, picture out: colour, row, column
    float unfit(const std::vector<uint8_t> &rgb);
    std::string setup() const;

private:
    struct Body;
    Body *body_;
};

std::vector<float> noise(uint64_t seed);
std::vector<uint8_t> to_rgb(const std::vector<float> &points);
// The way the checker's makers shrink a picture: bicubic, over all points that fall together.
std::vector<float> shrink(const std::vector<uint8_t> &rgb, int32_t from, int32_t to);

} // namespace pictures
} // namespace elvyn
