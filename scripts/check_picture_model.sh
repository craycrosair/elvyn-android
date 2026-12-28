#!/usr/bin/env bash
# Downloads the picture model named in ModelCatalog.kt, checks sizes and SHA-256, turns it into the files that a phone
# keeps and makes pictures with it.
#   scripts/check_picture_model.sh [REQUESTS OUTPUT]
# REQUESTS is a text file with one request in each line; the pictures go to OUTPUT. Without them it makes one.
# Needs about 1.5 GB of free disk, cmake, a C++20 compiler and the checkout from scripts/bootstrap_native.sh.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

CATALOG=core/models/src/main/kotlin/com/elvyn/core/models/ModelCatalog.kt
BUILD="build/model-check"
FILES="build/picture-model"
mkdir -p "$FILES"

at="$(sed -n 's/^ *private const val PAINTER_AT = "\(.*\)"$/\1/p' "$CATALOG")"
fetch() { # id in the catalog, file name that elvyn_picture_check wants
    local entry url size sha
    entry="$(sed -n "/id = \"$1\"/,/^        ),/p" "$CATALOG")"
    field() { sed -n "s/^ *$1 = \"\{0,1\}\([^\",]*\).*/\1/p" <<< "$entry"; }
    url="$(field downloadUrl)"; url="${url/\$PAINTER_AT/$at}"
    size="$(field expectedSizeBytes | tr -d '_L')"
    sha="$(field expectedSha256)"
    [[ "$url" == https://* && -n "$size" && -n "$sha" ]] || { echo "Catalog entry $1 is incomplete" >&2; exit 1; }
    curl -fsSL --retry 3 -o "$FILES/$2" "$url"
    [[ "$(stat -c %s "$FILES/$2")" == "$size" ]] || { echo "FAIL: $1 has another size" >&2; exit 1; }
    sha256sum -c - <<< "$sha  $FILES/$2"
}

cmake -S core/inference/src/test/cpp -B "$BUILD" \
    -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF \
    -DLLAMA_BUILD_COMMON=ON -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF \
    -DLLAMA_BUILD_TOOLS=OFF -DLLAMA_BUILD_SERVER=OFF -DLLAMA_BUILD_APP=OFF \
    -DLLAMA_OPENSSL=OFF -DGGML_OPENMP=OFF -DGGML_NATIVE=OFF > /dev/null
cmake --build "$BUILD" --target elvyn_picture_check elvyn_fast --parallel "$(nproc)" | tail -n 1

rm -f "$FILES"/*.gguf
fetch pictures-words words.safetensors
fetch pictures-letters tokenizer.json
fetch pictures-painter painter.safetensors
fetch pictures-checker checker.safetensors
"$BUILD/elvyn_picture_check" "$FILES" "$@" 2> "$FILES/log.txt" || { tail -n 30 "$FILES/log.txt" >&2; exit 1; }
