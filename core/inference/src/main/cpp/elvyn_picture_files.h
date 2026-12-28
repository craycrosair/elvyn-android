#pragma once

#include <string>

// Turns the picture model as its makers publish it into two files that the engine reads directly, half as large.
// Runs once, on the phone, after the download. Free of JNI and Android calls: tested in core/inference/src/test/cpp.
namespace elvyn {

struct PictureDownload {
    std::string words;   // the text encoder, safetensors
    std::string letters; // its tokenizer.json
    std::string painter; // the image model, safetensors
    std::string checker; // the model that looks at every finished picture, safetensors
};

struct PictureFiles {
    std::string words;   // for llama.cpp
    std::string painter; // for elvyn_pictures.cpp, with the checker in it
};

// Writes both files, or neither. Returns false and says why when a download is damaged or the storage is full.
bool build_picture_files(const PictureDownload &from, const PictureFiles &to, std::string *why);

// Marks a painter file that this version can read.
inline constexpr const char *kPictureFormatKey = "coco.pictures.format";
inline constexpr unsigned kPictureFormat = 1;

} // namespace elvyn
