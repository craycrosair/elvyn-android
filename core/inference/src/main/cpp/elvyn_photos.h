#pragma once

#include <cstddef>
#include <cstdint>
#include <list>
#include <memory>
#include <string>
#include <vector>

#include "elvyn_prompt.h"
#include "llama.h"

struct common_batch;

namespace elvyn {

// A photo as a model reads it: one row of numbers for each piece of the picture, made by the model's photo reader
// ("mmproj" file). The reader takes up to a gigabyte, so it is loaded for one photo and freed again. The rows are small.
struct Photo {
    std::string id;
    std::vector<llama_token> before; // the model's own marks around a photo
    std::vector<llama_token> after;
    int32_t n_tokens = 0;
    int32_t n_embd = 0;
    std::vector<float> rows;   // n_tokens * n_embd
    std::vector<int32_t> grid; // for models that count in rows and columns: t, y, x, z of each token, else empty
    int32_t n_pos = 0;         // how far the photo moves the position of what follows

    // Takes the place of a photo's tokens where prompts are compared, so another photo is another prompt.
    llama_token stand_in(int32_t i) const;
};

// In a file of its own, because only this part needs llama.cpp's multimodal library.
// Runs the photo reader over an RGB picture of width * height * 3 bytes. Returns null and says why when it cannot.
// This takes seconds on a phone and cannot be stopped in between.
std::unique_ptr<Photo> read_photo(const llama_model *model, const std::string &reader_path, const std::string &id,
                                  const uint8_t *rgb, uint32_t width, uint32_t height, int32_t threads, std::string *why);

// The photos of the chat that were read last. Not thread-safe.
class PhotoShelf {
public:
    void put(std::unique_ptr<Photo> photo);
    std::shared_ptr<const Photo> find(const std::string &id);
    void clear() { photos_.clear(); }

    // More than a prompt may hold, so that none of them goes while they are used.
    static constexpr size_t kMost = 8;

private:
    std::list<std::shared_ptr<const Photo>> photos_; // newest first
};

// Adds tokens [from, from + count) of the prompt to the batch. They must be all of one photo or all text.
void add_to_batch(common_batch &batch, const Prompt &prompt, size_t from, size_t count);

} // namespace elvyn
