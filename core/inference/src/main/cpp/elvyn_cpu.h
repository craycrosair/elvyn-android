#pragma once

#include <string>

// ggml's processor code comes twice: a copy that runs on every phone, built into the engine, and a faster one for
// processors from about 2018 on (ARMv8.2 with dot product and half precision) in a library of its own.
// Free of JNI and Android calls: tested on the host in core/inference/src/test/cpp.
namespace elvyn {

// True when this processor can run the faster copy.
bool can_use_fast_cpu();

// Replaces the built-in copy with the one in `library`. Call once, before any model is loaded.
// False leaves the built-in copy in place, so the engine always works.
bool use_fast_cpu(const std::string &library);

// Whether ARM's KleidiAI routines, which only the faster copy has, are in use.
bool kleidiai_in_use();

} // namespace elvyn
