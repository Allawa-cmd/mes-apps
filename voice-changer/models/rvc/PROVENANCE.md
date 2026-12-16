# PROVENANCE: neural voice (RVC)

VoixElle's "Voix neuronale" uses Retrieval-based Voice Conversion v2 (RVC-Project). The ONNX
files here were exported on this computer by `tools/rvc/export_rvc.py` (torch 2.15.0 CPU, legacy
TorchScript exporter, opset 17) from the RVC-Project's published weights.

| file | what | source | licence |
|---|---|---|---|
| `hubert.onnx` | HuBERT base, layer-12 features (16 kHz audio [1, N] -> [1, N/320, 768]) | `lj1995/VoiceConversionWebUI` `hubert_base/` (HF format of fairseq HuBERT base; `pytorch_model.bin` sha256 `cc8c20f4…42ef5`) | MIT (RVC-Project), HuBERT weights from fairseq (MIT) |
| `rvc_g48k_T100_R24.onnx` | RVC v2 48 kHz generator, window 100 frames (1 s), decodes the last 24 (live voice and files) | `lj1995/VoiceConversionWebUI` `pretrained_v2/f0G48k.pth` (sha256 `b5d51f58…2764a4`) | MIT |
| `rvc_g48k_T600_R600.onnx` | the same generator, 6 s windows decoded whole (measurements: `--rvc-file`, `--tune-natural`) | same | MIT |

The generator's speaker table (109 speakers) was trained by the RVC-Project on the **VCTK corpus**
(CSTR, University of Edinburgh, CC BY 4.0): speakers who recorded for an openly licensed speech
database. VoixElle offers four of them, chosen by measurement (`src/rvc.rs`, `VOICES`). Nobody is
imitated without consent; the person's own voice is never sent anywhere.

The generator is traced for a fixed window (its relative attention is traced for that length),
and its sine source takes its starting phase as an input (`phase`) instead of a random one, so
overlapping windows join smoothly. Everything else is the upstream model unchanged.

sha256:
- `hubert.onnx` 5747be6f739509460be08bab490fda6cbeaddcf6148931ead3853348f4d86754
- `rvc_g48k_T100_R24.onnx` d72e86d5793dab39daf3b616f9ea18cda31b82dd68a7302bb937e281b265360e
- `rvc_g48k_T600_R600.onnx` c95045069af6c7a59da65d40d0b8623121b37d223a74fcdc43a6a9e565921821

Upstream code: https://github.com/RVC-Project/Retrieval-based-Voice-Conversion-WebUI (MIT; copy of
the model modules used for export in `tools/rvc/upstream`, with its LICENSE).
