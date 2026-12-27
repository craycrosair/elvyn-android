#!/usr/bin/env bash
# Fetches the exact llama.cpp commit recorded in third_party/llama.cpp.pin.
# Safe to re-run: it never modifies an existing checkout, it only reports a mismatch.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PIN="$ROOT/third_party/llama.cpp.pin"
DEST="$ROOT/third_party/llama.cpp"

value() { sed -n "s/^$1=//p" "$PIN" | head -n1; }
REPO="$(value repo)"
TAG="$(value tag)"
COMMIT="$(value commit)"

if [[ ! -e "$DEST" ]]; then
    git clone --depth 1 --branch "$TAG" "$REPO" "$DEST"
fi

ACTUAL="$(git -C "$DEST" rev-parse HEAD)"
if [[ "$ACTUAL" != "$COMMIT" ]]; then
    echo "llama.cpp is at $ACTUAL but the pin requires $COMMIT" >&2
    exit 1
fi
echo "llama.cpp $TAG verified at $COMMIT"
