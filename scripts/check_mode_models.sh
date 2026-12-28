#!/usr/bin/env bash
# Downloads the default model of each work mode, or only the catalog ids given, checks size and SHA-256 against
# ModelCatalog.kt, then loads it with the pinned llama.cpp and asks it two questions. A model that sees is also shown
# two pictures.
# Needs about 3 GB of free disk per model, cmake, a C++20 compiler and the checkout from scripts/bootstrap_native.sh.
# Files go under build/, which Git ignores, and each model is removed after its check.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

MODELS=core/models/src/main/kotlin/com/elvyn/core/models
if [[ $# -gt 0 ]]; then
    IDS=("$@")
else
    mapfile -t IDS < <(sed -n 's/^ *WorkMode\.[A-Z]* -> "\([a-z0-9-]*\)"$/\1/p' "$MODELS/WorkModes.kt")
fi
[[ ${#IDS[@]} -gt 0 ]] || { echo "No mode models found in WorkModes.kt" >&2; exit 1; }

BUILD="build/model-check"
cmake -S core/inference/src/test/cpp -B "$BUILD" \
    -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF \
    -DLLAMA_BUILD_COMMON=ON -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF \
    -DLLAMA_BUILD_TOOLS=OFF -DLLAMA_BUILD_SERVER=OFF -DLLAMA_BUILD_APP=OFF \
    -DLLAMA_OPENSSL=OFF -DGGML_OPENMP=OFF -DGGML_NATIVE=OFF > /dev/null
cmake --build "$BUILD" --target elvyn_model_check elvyn_fast --parallel "$(nproc)" | tail -n 1

for id in "${IDS[@]}"; do
    if [[ "$id" == meaning-* ]]; then
        entry="$(sed -n "/id = \"$id\"/,/^    )/p" "$MODELS/ModelCatalog.kt")"
        field() { sed -n "s/^ *$1 = \"\{0,1\}\([^\",]*\).*/\1/p" <<< "$entry"; }
        file="$BUILD/$id.gguf"
        echo "== $id"
        cmake --build "$BUILD" --target elvyn_meaning_check --parallel "$(nproc)" | tail -n 1
        curl -fsSL --retry 3 -o "$file" "$(field downloadUrl)"
        [[ "$(stat -c %s "$file")" == "$(field expectedSizeBytes | tr -d '_L')" ]] || { echo "FAIL: the search model has another size" >&2; exit 1; }
        sha256sum -c - <<< "$(field expectedSha256)  $file"
        "$BUILD/elvyn_meaning_check" "$file" 2> "$BUILD/$id.log" || { tail -n 30 "$BUILD/$id.log" >&2; exit 1; }
        rm -f "$file"
        continue
    fi
    if [[ "$id" == voice-* ]]; then
        entry="$(sed -n "/id = \"$id\"/,/^    )/p" "$MODELS/ModelCatalog.kt")"
        field() { sed -n "s/^ *$1 = \"\{0,1\}\([^\",]*\).*/\1/p" <<< "$entry"; }
        file="$BUILD/$id.gguf"
        echo "== $id"
        cmake --build "$BUILD" --target elvyn_voice_check --parallel "$(nproc)" | tail -n 1
        curl -fsSL --retry 3 -o "$file" "$(field downloadUrl)"
        echo "$(stat -c %s "$file") bytes"
        [[ "$(stat -c %s "$file")" == "$(field expectedSizeBytes | tr -d '_L')" ]] || { echo "FAIL: the voice has another size" >&2; exit 1; }
        sha256sum -c - <<< "$(field expectedSha256)  $file"
        # Someone else changed the makers' files into this format, so compare the weights with what the makers published.
        made="$BUILD/voice-original"
        mkdir -p "$made"
        from="https://huggingface.co/supertone-oss-archive/supertonic-3/resolve/3cadd1ee6394adea1bd021217a0e650ede09a323"
        for part in onnx/{duration_predictor,text_encoder,vector_estimator,vocoder}.onnx onnx/unicode_indexer.json voice_styles/{F,M}{1,2,3,4,5}.json; do
            curl -fsSL --retry 3 -o "$made/${part##*/}" "$from/$part"
        done
        python3 -m venv "$BUILD/venv"
        "$BUILD/venv/bin/pip" -q install numpy==2.4.6 onnx==1.22.0 pyyaml tqdm requests
        PYTHONPATH=third_party/llama.cpp/gguf-py "$BUILD/venv/bin/python" scripts/compare_voice_file.py "$file" "$made"
        rm -rf "$made"
        "$BUILD/elvyn_voice_check" "$file" 2> "$BUILD/$id.log" || { tail -n 30 "$BUILD/$id.log" >&2; exit 1; }
        rm -f "$file"
        continue
    fi
    entry="$(sed -n "/id = \"$id\"/,/^        ),/p" "$MODELS/ModelCatalog.kt")"
    field() { sed -n "s/^ *$1 = \"\{0,1\}\([^\",]*\).*/\1/p" <<< "$entry"; }
    url="$(field downloadUrl)"
    size="$(field expectedSizeBytes | tr -d '_L')"
    sha="$(field expectedSha256)"
    [[ -n "$url" && -n "$size" && -n "$sha" ]] || { echo "Catalog entry $id is incomplete" >&2; exit 1; }

    echo "== $id"
    file="$BUILD/$id.gguf"
    curl -fsSL --retry 3 -o "$file" "$url"
    actual="$(stat -c %s "$file")"
    [[ "$actual" == "$size" ]] || { echo "FAIL: size is $actual, catalog says $size" >&2; exit 1; }
    sha256sum -c - <<< "$sha  $file"
    # The file with which the model sees photos, when the catalog names one.
    reader=()
    eyes="$(field photoReader)"
    if [[ -n "$eyes" ]]; then
        entry="$(sed -n "/val $eyes = /,/^    )/p" "$MODELS/ModelCatalog.kt")"
        reader=("$BUILD/$id-photo-reader.gguf")
        curl -fsSL --retry 3 -o "${reader[0]}" "$(field downloadUrl)"
        [[ "$(stat -c %s "${reader[0]}")" == "$(field expectedSizeBytes | tr -d '_L')" ]] || { echo "FAIL: the photo reader has another size" >&2; exit 1; }
        sha256sum -c - <<< "$(field expectedSha256)  ${reader[0]}"
        entry="$(sed -n "/id = \"$id\"/,/^        ),/p" "$MODELS/ModelCatalog.kt")"
    fi
    "$BUILD/elvyn_model_check" "$file" ${reader[@]+"${reader[@]}"} 2> "$BUILD/$id.log" > "$BUILD/$id.txt" || { cat "$BUILD/$id.txt"; tail -n 30 "$BUILD/$id.log" >&2; exit 1; }
    cat "$BUILD/$id.txt"
    storage="$(field fromStorageBytes | tr -d '_L')"
    for fact in "architecture: $(field architecture)" "read from storage: ${storage:-0}"; do
        grep -qxF "$fact" "$BUILD/$id.txt" || { echo "FAIL: the catalog says '$fact'" >&2; exit 1; }
    done
    rm -f "$file" ${reader[@]+"${reader[@]}"}
done
