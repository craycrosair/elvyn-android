#include "elvyn_photos.h"

#include <algorithm>
#include <array>
#include <functional>

#include "common.h"

namespace elvyn {

llama_token Photo::stand_in(int32_t i) const {
    // Below -1, which means "no token", so it can never be a real one.
    const auto start = static_cast<uint32_t>(std::hash<std::string>{}(id));
    return -2 - static_cast<llama_token>((start + static_cast<uint32_t>(i)) & 0x3fffffffU);
}

void PhotoShelf::put(std::unique_ptr<Photo> photo) {
    photos_.remove_if([&](const auto &p) { return p->id == photo->id; });
    photos_.push_front(std::move(photo));
    if (photos_.size() > kMost) photos_.pop_back();
}

std::shared_ptr<const Photo> PhotoShelf::find(const std::string &id) {
    const auto at = std::find_if(photos_.begin(), photos_.end(), [&](const auto &p) { return p->id == id; });
    if (at == photos_.end()) return nullptr;
    photos_.splice(photos_.begin(), photos_, at);
    return photos_.front();
}

void add_to_batch(common_batch &batch, const Prompt &prompt, size_t from, size_t count) {
    const PhotoSpan *span = prompt.photo_at(from);
    for (size_t i = from; i < from + count; ++i) {
        const bool want_logit = i + 1 == prompt.tokens.size();
        if (span == nullptr) {
            batch.add(prompt.tokens[i], prompt.pos[i], 0, want_logit);
            continue;
        }
        const Photo &photo = *span->photo;
        const size_t row = i - span->begin;
        const auto width = static_cast<size_t>(photo.n_embd);
        std::array<llama_pos, GGML_MROPE_SECTIONS> pos{};
        if (photo.grid.empty()) {
            pos[0] = prompt.pos[i];
        } else {
            for (size_t axis = 0; axis < 4; ++axis) pos[axis] = prompt.pos[span->begin] + photo.grid[row * 4 + axis];
        }
        batch.add_embd({photo.rows.data() + row * width, 1, width}, pos.data(), 0, want_logit);
    }
}

} // namespace elvyn
