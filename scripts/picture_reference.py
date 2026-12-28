#!/usr/bin/env python3
"""Computes with PyTorch what core/inference/src/test/cpp/elvyn_pictures_test.cpp expects.

An independent, small version of MiniT2I's few-step sampler, T5's encoder from transformers and the checker from timm.
Needs torch, transformers, timm, safetensors, pillow and numpy.

  build/native-host-tests/elvyn_pictures_test --write /tmp/tiny
  python3 scripts/picture_reference.py /tmp/tiny > core/inference/src/test/cpp/elvyn_pictures_expected.inc
"""
import math
import sys

import numpy as np
import torch
import torch.nn.functional as F
from safetensors.torch import load_file

HEAD = 64


class Painter:
    def __init__(self, path):
        self.w = {k.removeprefix("model.net."): v.float() for k, v in load_file(path).items()}
        self.d = self.w["txt_embedder.weight"].shape[0]
        self.count = lambda p: len({k.split(".")[1] for k in self.w if k.startswith(p)})

    def lin(self, n, x):
        return F.linear(x, self.w[n + ".weight"], self.w.get(n + ".bias"))

    def rms(self, n, x):
        return x * torch.rsqrt(x.pow(2).mean(-1, keepdim=True) + 1e-6) * self.w[n + ".weight"]

    def mlp(self, n, x):
        return self.lin(n + ".w2", F.silu(self.lin(n + ".w1", x)) * self.lin(n + ".w3", x))

    def waves(self, n, t):
        a = float(t) * torch.exp(-math.log(1e4) * torch.arange(128) / 128)
        return self.lin(n + ".mlp.2", F.silu(self.lin(n + ".mlp.0", torch.cat([a.cos(), a.sin()])[None])))

    def heads(self, n, x):
        return self.lin(n, x).reshape(len(x), 3, self.d // HEAD, HEAD).permute(1, 2, 0, 3)

    def attend(self, block, q, k, v, angles):
        def turn(x):
            a = torch.cat([angles, angles], -1)
            left, right = x.chunk(2, -1)
            return x * a.cos() + torch.cat([-right, left], -1) * a.sin()

        q, k = turn(self.rms(block + "q_norm", q)), turn(self.rms(block + "k_norm", k))
        return F.scaled_dot_product_attention(q[None], k[None], v[None])[0].transpose(0, 1).reshape(-1, self.d)

    def see(self, z, h, omega, t_min, t_max, rows):
        w, n, d = self.w, len(rows), self.d
        x = F.conv2d(z, w["img_embedder.proj1.weight"], stride=16)
        x = F.conv2d(x, w["img_embedder.proj2.weight"], w["img_embedder.proj2.bias"]).flatten(2)[0].T
        omega_ = 1 / 1e4 ** (torch.arange(d // 4) / (d / 4))
        grid = torch.arange(32.0)
        place = lambda p: torch.cat([(p[:, None] * omega_).sin(), (p[:, None] * omega_).cos()], 1)
        x = x + torch.cat([place(grid.repeat(32)), place(grid.repeat_interleave(32))], 1)
        text = torch.cat([self.lin("txt_embedder", rows), w["text_mask_embedding"][0].expand(256 - n, d)])
        whole = rows.sum(0, keepdim=True) / 256
        facts = torch.cat([
            w["context_tokens"][0] + self.lin("aux_pooled_embedder", whole) + (1 - n / 256) * w["pooled_mask_embedding"],
            w["omega_tokens"][0] + self.waves("omega_embedder", 1 - 1 / omega),
            w["t_min_tokens"][0] + self.waves("t_min_embedder", t_min),
            w["t_max_tokens"][0] + self.waves("t_max_embedder", t_max),
            w["time_tokens"][0] + self.waves("h_embedder", h)])
        text = torch.cat([facts, text])
        lead = len(text)
        along = torch.arange(lead)[:, None] * (1 / 1e4 ** (torch.arange(0, HEAD, 2) / HEAD))
        freq = 1 / 1e4 ** (torch.arange(0, 32, 2) / 32)
        tiles = torch.cat([grid.repeat_interleave(32)[:, None] * freq, grid.repeat(32)[:, None] * freq], -1)
        angles = torch.cat([along, tiles])
        angles[:len(facts)] = 0
        for i in range(self.count("txt_preamble_blocks.")):
            p = f"txt_preamble_blocks.{i}."
            text = text + self.lin(p + "attn_proj", self.attend(p, *self.heads(p + "qkv", self.rms(p + "norm1", text)), along))
            text = text + self.mlp(p + "mlp", self.rms(p + "norm2", text))
        for i in range(self.count("double_blocks.")):
            p = f"double_blocks.{i}."
            both = torch.cat([self.heads(p + "txt_qkv", self.rms(p + "txt_norm1", text)), self.heads(p + "img_qkv", self.rms(p + "img_norm1", x))], 2)
            seen = self.attend(p, *both, angles)
            x = x + self.lin(p + "img_attn_proj", seen[lead:])
            text = text + self.lin(p + "txt_attn_proj", seen[:lead])
            x = x + self.mlp(p + "img_mlp", self.rms(p + "img_norm2", x))
            text = text + self.mlp(p + "txt_mlp", self.rms(p + "txt_norm2", text))
        out = self.lin("final_layer.linear", self.rms("final_layer.norm_final", x)).reshape(32, 32, 16, 16, 3)
        return torch.einsum("hwpqc->chpwq", out).reshape(1, 3, 512, 512)

    def paint(self, z, rows, steps=4):
        for i in range(steps):
            t = 1 - i / steps
            z = z - (1 / steps) * (z - self.see(z, 1 / steps, 12.0, 0.2, 0.8, rows)) / max(t, 0.05)
        return z


def main(folder):
    import timm
    from PIL import Image
    from transformers import T5Config, T5EncoderModel

    torch.set_grad_enabled(False)
    config = T5Config(vocab_size=48, d_model=64, d_kv=16, d_ff=128, num_layers=2, num_heads=2, feed_forward_proj="gated-gelu", layer_norm_epsilon=1e-6)
    encoder = T5EncoderModel(config).eval()
    encoder.load_state_dict(load_file(folder + "/words.safetensors"), strict=False)
    rows = encoder(input_ids=torch.tensor([[3, 4, 5, 1]])).last_hidden_state[0]
    noise = torch.from_numpy(np.fromfile(folder + "/noise.bin", dtype=np.float32)).reshape(1, 3, 512, 512)
    points = Painter(folder + "/painter.safetensors").paint(noise, rows).flatten()

    index = np.arange(512 * 512 * 3)
    stripes = ((index // 7 + index // 1536 * 3) % 256).astype(np.uint8).reshape(512, 512, 3)
    small = np.asarray(Image.fromarray(stripes).resize((384, 384), Image.BICUBIC), dtype=np.float32)
    checker = timm.create_model("vit_tiny_patch16_384", embed_dim=64, num_heads=1, depth=2, mlp_ratio=2, num_classes=2).eval()
    checker.load_state_dict(load_file(folder + "/checker.safetensors"))
    unfit = checker(torch.from_numpy(small / 127.5 - 1).permute(2, 0, 1)[None]).softmax(-1)[0, 0].item()

    show = lambda values: ", ".join(f"{float(v):.6f}f" for v in values)
    print("// Made by scripts/picture_reference.py. Do not edit.")
    print(f"static constexpr float kRows[] = {{{show(rows.flatten()[::11])}}};")
    print(f"static constexpr float kPoints[] = {{{show(points[::12289])}}};")
    print(f"static constexpr float kUnfit = {unfit:.6f}f;")

    mine = {n: np.fromfile(f"{folder}/{n}.bin", dtype=np.float32) for n in ("rows", "points", "small")}
    for name, right in (("rows", rows.flatten().numpy()), ("points", points.numpy()), ("small", small.flatten())):
        off = np.abs(mine[name] - right)
        print(f"{name}: largest difference {off.max():.5f}, middle {np.median(off):.6f}, size {np.abs(right).mean():.5f}", file=sys.stderr)


if __name__ == "__main__":
    main(sys.argv[1])
