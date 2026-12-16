"""Export the RVC v2 pieces VoixElle needs to ONNX (run with tools/rvcenv's Python):

    python -I export_rvc.py <upstream dir> <generator .pth> <hubert dir> <out dir> <what> [T R]

what = "hubert": hubert.onnx, HuBERT base (the RVC-Project's HF-format copy), 16 kHz audio [1, N]
  -> layer-12 features [1, N/320, 768], what RVC v2 voices are trained on. N is dynamic.
what = "gen": rvc_g48k_T<T>_R<R>.onnx, the RVC v2 48 kHz generator for a window of exactly T frames
  (100 per second; its relative attention is traced for that length, so T is fixed) that
  decodes only the last R frames. Inputs: phone [1, T, 768], pitch [1, T] (coarse 1-255),
  pitchf [1, R] (Hz of the decoded frames, 0 = unvoiced), phase [1] (phase of the voice's
  sine source at the first decoded frame, 0..1, so consecutive windows join smoothly), sid [1]
  (speaker), rnd [1, 192, T] (normal noise x 0.66666). Output audio [1, 1, 480 R].

The generator weights come from the RVC-Project's pretrained v2 model (MIT), trained on the
VCTK corpus (CC BY 4.0): 109 recorded speakers, selected with `sid`.
"""

import json
import os
import sys

import numpy as np
import torch
from torch import nn

upstream, pth, hubert_dir, out_dir, what = sys.argv[1:6]
sys.path.insert(0, upstream)
os.makedirs(out_dir, exist_ok=True)
torch.set_grad_enabled(False)


def export_gen(T, R):
    from infer.module.models import SynthesizerTrnMs768NSFsid

    cfg = json.load(open(os.path.join(upstream, "configs", "v2", "48k.json")))
    m, d, t = cfg["model"], cfg["data"], cfg["train"]
    net = SynthesizerTrnMs768NSFsid(
        d["filter_length"] // 2 + 1,
        t["segment_size"] // d["hop_length"],
        m["inter_channels"],
        m["hidden_channels"],
        m["filter_channels"],
        m["n_heads"],
        m["n_layers"],
        m["kernel_size"],
        m["p_dropout"],
        m["resblock"],
        m["resblock_kernel_sizes"],
        m["resblock_dilation_sizes"],
        m["upsample_rates"],
        m["upsample_initial_channel"],
        m["upsample_kernel_sizes"],
        m["spk_embed_dim"],
        m["gin_channels"],
        d["sampling_rate"],
        is_half=False,
    )
    ckpt = torch.load(pth, map_location="cpu", weights_only=True)
    sd = ckpt.get("model", ckpt.get("weight", ckpt))
    missing, unexpected = net.load_state_dict(sd, strict=False)
    print("missing:", [k for k in missing if not k.startswith("enc_q")][:10], "unexpected:", unexpected[:10])
    net.eval()
    net.remove_weight_norm()
    del net.enc_q
    print("speakers:", tuple(net.emb_g.weight.shape))

    sine = net.dec.m_source.l_sin_gen

    # The sine source starts at the phase given as an input instead of a random one, so two
    # overlapping windows produce the same excitation where they overlap.
    def f02sine(f0, upp):
        rad = f0 / sine.sampling_rate * torch.arange(1, upp + 1, device=f0.device)
        rad2 = torch.fmod(rad[..., -1:].float() + 0.5, 1.0) - 0.5
        rad_acc = rad2.cumsum(dim=1).fmod(1.0).to(f0)
        rad = rad + torch.nn.functional.pad(rad_acc, (0, 0, 1, -1))
        rad = rad.reshape(f0.shape[0], -1, 1)
        rad = rad + sine.phase0.reshape(1, 1, 1)
        return torch.sin(2 * np.pi * rad)

    sine._f02sine = f02sine
    flow_ctx = 24

    class Gen(nn.Module):
        def __init__(self, n):
            super().__init__()
            self.n = n

        def forward(self, phone, pitch, pitchf, phase, sid, rnd):
            g = self.n.emb_g(sid).unsqueeze(-1)
            lengths = torch.full((1,), T, dtype=torch.int64)
            m_p, logs_p, x_mask = self.n.enc_p(phone, pitch, lengths)
            head = T - R
            fh = max(head - flow_ctx, 0)
            dh = head - fh
            m_p, logs_p, x_mask = m_p[:, :, fh:], logs_p[:, :, fh:], x_mask[:, :, fh:]
            z_p = (m_p + torch.exp(logs_p) * rnd[:, :, fh:]) * x_mask
            z = self.n.flow(z_p, x_mask, g=g, reverse=True)
            z = z[:, :, dh : dh + R]
            sine.phase0 = phase
            return self.n.dec(z, pitchf, g=g)

    gen = Gen(net).eval()
    phone = torch.randn(1, T, 768)
    pitch = torch.randint(1, 255, (1, T), dtype=torch.int64)
    pitchf = torch.rand(1, R) * 300 + 100
    phase = torch.zeros(1)
    sid = torch.tensor([0], dtype=torch.int64)
    rnd = torch.randn(1, 192, T) * 0.66666
    y = gen(phone, pitch, pitchf, phase, sid, rnd)
    print("generator test output:", tuple(y.shape))
    gpath = os.path.join(out_dir, f"rvc_g48k_T{T}_R{R}.onnx")
    torch.onnx.export(
        gen,
        (phone, pitch, pitchf, phase, sid, rnd),
        gpath,
        input_names=["phone", "pitch", "pitchf", "phase", "sid", "rnd"],
        output_names=["audio"],
        opset_version=17,
        dynamo=False,
    )
    print("wrote", gpath, os.path.getsize(gpath))


def export_hubert():
    from transformers import HubertModel

    hub = HubertModel.from_pretrained(hubert_dir).float().eval()

    class Hub(nn.Module):
        def __init__(self, h):
            super().__init__()
            self.h = h

        def forward(self, source):
            return self.h(source).last_hidden_state

    hb = Hub(hub).eval()
    x = torch.randn(1, 32000) * 0.1
    f = hb(x)
    print("hubert test output:", tuple(f.shape))
    hpath = os.path.join(out_dir, "hubert.onnx")
    torch.onnx.export(
        hb,
        (x,),
        hpath,
        input_names=["source"],
        output_names=["features"],
        dynamic_axes={"source": {1: "N"}, "features": {1: "F"}},
        opset_version=17,
        dynamo=False,
    )
    print("wrote", hpath, os.path.getsize(hpath))


if what == "hubert":
    export_hubert()
else:
    export_gen(int(sys.argv[6]), int(sys.argv[7]))
