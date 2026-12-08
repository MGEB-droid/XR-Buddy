"""Exports Depth Anything V2 Small to LiteRT at a fixed input size for XR Buddy's DepthEngine.

Input [1, 3, H, W] float32 RGB, ImageNet-normalized by the caller; output [1, H, W] relative inverse
depth (larger = nearer). Built from the original code (github.com/DepthAnything/Depth-Anything-V2,
commit a561b849) and weights (HF depth-anything/Depth-Anything-V2-Small, depth_anything_v2_vits.pth;
the Small model is Apache-2.0). See README.md for the environment.

The stock graph converts but the LiteRT GPU backend either rejects it or silently computes garbage,
so the model is rewritten before conversion (same maths, checked against the stock model):
  - position embeddings interpolated once for the fixed size, CLS token concatenated without
    expand() (else GATHER_ND / BROADCAST_TO, unsupported);
  - attention with separate q/k/v Linears and 4D tensors only (the stock 5D reshape is rejected);
  - LayerNorm means as a Linear to one output, LayerScale folded into the Linear before it (the
    converter reduces means to 1D tensors that the GPU lays out wrongly).
Weights stay float32: the GPU rejects this graph with int8 weights, and float16 weights run slower.

Usage: python export_depth_model.py <repo_dir> <weights.pth> <height> <width> <out.tflite>
"""
import os
import sys

import torch



def freeze_tokens(backbone, h, w):
    """Position embeddings interpolated once for the fixed size, CLS token concatenated without
    expand(): both otherwise lower to ops the LiteRT GPU backend rejects (GATHER_ND, BROADCAST_TO)."""
    n = (h // 14) * (w // 14)
    with torch.no_grad():
        pos = backbone.interpolate_pos_encoding(torch.zeros(1, n + 1, backbone.embed_dim), h, w).clone()
    backbone.register_buffer("fixed_pos", pos)
    backbone.register_buffer("fixed_cls", backbone.cls_token.detach().clone())
    assert backbone.register_tokens is None

    def prepare_tokens_with_masks(x, masks=None):
        x = backbone.patch_embed(x)
        return torch.cat((backbone.fixed_cls, x), dim=1) + backbone.fixed_pos

    backbone.prepare_tokens_with_masks = prepare_tokens_with_masks


def split_attention(backbone):
    """The original attention runs one qkv Linear and reshapes it to 5D (B, N, 3, heads, dim), which
    the GPU backend cannot do (4D at most). Split it into q, k and v Linears and keep every tensor 4D."""
    for blk in backbone.blocks:
        a = blk.attn
        c = a.qkv.in_features
        for i, name in enumerate("qkv"):
            lin = torch.nn.Linear(c, c, bias=a.qkv.bias is not None)
            with torch.no_grad():
                lin.weight.copy_(a.qkv.weight[i * c:(i + 1) * c])
                if a.qkv.bias is not None:
                    lin.bias.copy_(a.qkv.bias[i * c:(i + 1) * c])
            setattr(a, name + "_lin", lin)

        def forward(x, attn_bias=None, a=a):
            b, n, c = x.shape
            h = a.num_heads
            q = a.q_lin(x).reshape(b, n, h, c // h).transpose(1, 2) * a.scale
            k = a.k_lin(x).reshape(b, n, h, c // h).transpose(1, 2)
            v = a.v_lin(x).reshape(b, n, h, c // h).transpose(1, 2)
            attn = (q @ k.transpose(-2, -1)).softmax(dim=-1)
            x = (attn @ v).transpose(1, 2).reshape(b, n, c)
            return a.proj(x)

        a.forward = forward


class KeepDimLayerNorm(torch.nn.Module):
    """LayerNorm written out with keepdim means. The converter's own lowering reduces to a 1D [N]
    tensor and reshapes back, and the GPU backend lays such 1D tensors out differently
    ({N,1,1} vs {1,1,N}), silently producing garbage."""

    def __init__(self, ln):
        super().__init__()
        self.weight, self.bias, self.eps = ln.weight, ln.bias, ln.eps
        # Means as a matmul with a 1/C vector: the converter strips keepdim from reductions, but a
        # Linear to one output keeps the [1, N, 1] shape.
        c = ln.weight.shape[0]
        self.register_buffer("avg", torch.full((1, c), 1.0 / c))

    def forward(self, x):
        mu = torch.nn.functional.linear(x, self.avg)
        d = x - mu
        var = torch.nn.functional.linear(d * d, self.avg)
        return d * torch.rsqrt(var + self.eps) * self.weight + self.bias


def simplify_blocks(backbone):
    """Fold LayerScale into the Linear before it and use KeepDimLayerNorm everywhere."""
    for blk in backbone.blocks:
        for ls, lin in ((blk.ls1, blk.attn.proj), (blk.ls2, blk.mlp.fc2)):
            if isinstance(ls, torch.nn.Identity):
                continue
            g = ls.gamma.detach()
            with torch.no_grad():
                lin.weight.mul_(g[:, None])
                lin.bias.mul_(g)
        blk.ls1 = torch.nn.Identity()
        blk.ls2 = torch.nn.Identity()
        blk.norm1 = KeepDimLayerNorm(blk.norm1)
        blk.norm2 = KeepDimLayerNorm(blk.norm2)
    backbone.norm = KeepDimLayerNorm(backbone.norm)


def main():
    repo, weights, h, w, out = sys.argv[1], sys.argv[2], int(sys.argv[3]), int(sys.argv[4]), sys.argv[5]
    assert h % 14 == 0 and w % 14 == 0, "sizes must be multiples of 14"
    sys.path.insert(0, repo)
    from depth_anything_v2.dpt import DepthAnythingV2

    model = DepthAnythingV2(encoder="vits", features=64, out_channels=[48, 96, 192, 384])
    model.load_state_dict(torch.load(weights, map_location="cpu"))
    model.eval()
    # interpolate_pos_encoding(x, w, h) takes the image sides in (dim 2, dim 3) order despite the names.
    sample = (torch.randn(1, 3, h, w),)
    with torch.no_grad():
        stock = model(*sample)
    freeze_tokens(model.pretrained, h, w)
    split_attention(model.pretrained)
    simplify_blocks(model.pretrained)
    with torch.no_grad():
        ref = model(*sample)
    print("patched vs stock torch:", float(abs(ref - stock).max()))
    print("torch output", tuple(ref.shape))

    import litert_torch
    edge = litert_torch.convert(model, sample)
    edge.export(out)
    print("max abs diff vs torch:", float(abs(torch.as_tensor(edge(*sample)) - ref).max()))
    print(out, os.path.getsize(out))


if __name__ == "__main__":
    main()
