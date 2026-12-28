#!/usr/bin/env python3
"""Checks that the voice file from huggingface.co/cstr holds exactly the weights that Supertone published (ADR-050).

Usage: compare_voice_file.py voice.gguf folder-of-the-original
Every table of the file must be one of the original's, only rounded to 16 bits or turned on its side.
Needs numpy, onnx and the gguf package of the pinned llama.cpp (PYTHONPATH=third_party/llama.cpp/gguf-py).
"""
import hashlib
import json
import pathlib
import sys

import numpy as np
import onnx
from gguf import GGMLQuantizationType, GGUFReader
from onnx import numpy_helper

voice, original = sys.argv[1], pathlib.Path(sys.argv[2])


def mark(values: np.ndarray) -> str:
    return hashlib.sha256(np.ascontiguousarray(values).tobytes()).hexdigest()


known = {np.float16: set(), np.float32: set()}


def learn(values: np.ndarray) -> None:
    values = values.astype(np.float32).squeeze()
    for form in (values, values.T):
        for kind, marks in known.items():
            marks.add(mark(form.astype(kind)))


for part in ("duration_predictor", "text_encoder", "vector_estimator", "vocoder"):
    graph = onnx.load(original / f"{part}.onnx").graph
    for table in graph.initializer:
        if table.data_type == onnx.TensorProto.FLOAT:
            learn(numpy_helper.to_array(table))
    for node in graph.node:
        if node.op_type == "Constant" and node.attribute[0].t.data_type == onnx.TensorProto.FLOAT:
            learn(numpy_helper.to_array(node.attribute[0].t))
for name in ("F1", "F2", "F3", "F4", "F5", "M1", "M2", "M3", "M4", "M5"):
    style = json.loads((original / f"{name}.json").read_text())
    for part in ("style_ttl", "style_dp"):
        learn(np.array(style[part]["data"], dtype=np.float32).reshape(style[part]["dims"]))
letters = np.array(json.loads((original / "unicode_indexer.json").read_text()), dtype=np.int32)

compared, wrong = 0, []
for tensor in GGUFReader(voice).tensors:
    if tensor.name.startswith(("text.nfkd", "text.ccc")):
        continue  # not used by the app
    compared += 1
    if tensor.name == "text.unicode_indexer":
        same = np.array_equal(np.asarray(tensor.data).reshape(-1), letters)
    else:
        kind = np.float16 if tensor.tensor_type == GGMLQuantizationType.F16 else np.float32
        same = mark(np.asarray(tensor.data, dtype=kind)) in known[kind]
    if not same:
        wrong.append(tensor.name)
print(f"{compared} tables compared, {len(wrong)} differ from the original: {wrong[:10]}")
sys.exit(1 if wrong or compared < 700 else 0)
