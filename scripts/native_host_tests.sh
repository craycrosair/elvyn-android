#!/usr/bin/env bash
# Builds and runs the native tests that need no Android SDK, device or model weights.
# Unoptimised on purpose: it compiles much faster and the test models are tiny.
# Needs cmake, a C++20 compiler and the checkout from scripts/bootstrap_native.sh.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

# A model of a kind that the engine does not know would be refused only after its download.
known="$(sed -n 's/^ *{ LLM_ARCH_[A-Z0-9_]*, *"\([^"]*\)" *},.*/\1/p' third_party/llama.cpp/src/llama-arch.cpp)"
[[ "$(wc -l <<< "$known")" -gt 100 ]] || { echo "Cannot read the list of architectures from llama.cpp" >&2; exit 1; }
sed -n '/SUPPORTED_ARCHITECTURES = setOf(/,/^    )/p' core/models/src/main/kotlin/com/elvyn/core/models/GgufMetadataParser.kt |
    grep -o '"[^"]*"' | tr -d '"' | while read -r arch; do
        grep -qxF -- "$arch" <<< "$known" || { echo "llama.cpp has no architecture '$arch'" >&2; exit 1; }
    done

BUILD="build/native-host-tests"
cmake -S core/inference/src/test/cpp -B "$BUILD" \
    -DCMAKE_BUILD_TYPE=Debug -DCMAKE_C_FLAGS_DEBUG=-O0 -DCMAKE_CXX_FLAGS_DEBUG=-O0 -DBUILD_SHARED_LIBS=OFF \
    -DLLAMA_BUILD_COMMON=ON -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF \
    -DLLAMA_BUILD_TOOLS=OFF -DLLAMA_BUILD_SERVER=OFF -DLLAMA_BUILD_APP=OFF \
    -DLLAMA_OPENSSL=OFF -DGGML_NATIVE=OFF -DGGML_OPENMP=OFF
cmake --build "$BUILD" --target elvyn_prompt_test elvyn_prompt_cache_test elvyn_speed_tuner_test elvyn_cores_test elvyn_sampler_test elvyn_reply_test elvyn_cpu_test elvyn_pictures_test elvyn_fast --parallel "$(nproc)"
ctest --test-dir "$BUILD" --output-on-failure --no-tests=error --parallel 2
