#pragma once

#include <cstdint>
#include <string>
#include <vector>

#include "llama-cpp.h"

namespace elvyn {

// A small model that turns a text into a direction: texts that mean similar things point in similar directions, also in
// different languages. It is separate from the chat model and has its own memory. Not thread-safe.
class MeaningModel {
public:
    bool load(const std::string &path, int32_t threads);

    // One signed byte for each dimension, the largest being 127 or -127, or nothing when the text cannot be read.
    // Only the direction counts. A text beyond the model's limit is read up to there.
    std::vector<int8_t> of(const std::string &text);

private:
    llama_model_ptr model_;
    llama_context_ptr ctx_;
};

} // namespace elvyn
