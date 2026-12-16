# VoixElle

> Real-time voice changer (male → female voice) for Windows, in Rust/egui: DSP pitch & formant shifting, RNNoise denoising, and neural voice conversion (kNN-VC, RVC v2) running locally through ONNX Runtime + DirectML.

Modificateur de voix **en temps réel** pour avoir une voix féminine réaliste. Tout tourne sur ton PC,
ta voix n'est envoyée nulle part.

## Ce qu'il fait

- **Voix classique (DSP)** : changement de hauteur et de formants, réglages et préréglages.
- **Débruitage neuronal** : RNNoise (port Rust `nnnoiseless`).
- **Voix IA** : conversion neuronale kNN-VC (WavLM + HiFi-GAN) et RVC v2 48 kHz, en direct ou sur fichier,
  accélérée par le GPU (DirectML).
- **Fichiers audio** : convertir un WAV/MP3/FLAC/OGG/M4A, comparer avant / après.
- Auto-test intégré (`selftest`) avec mesures et spectrogrammes.

## Compiler

Prérequis : [Rust](https://rustup.rs) (édition 2024), Windows.

```powershell
cargo build --release
```

### Modèles IA (non inclus, ~1,4 Go)

Les fichiers ONNX ne sont pas dans le dépôt. Leur provenance, leur licence (MIT / CC BY 4.0) et la
façon de les produire sont décrites dans :

- [`models/knnvc/PROVENANCE.md`](models/knnvc/PROVENANCE.md) — export ONNX de [bshall/knn-vc](https://github.com/bshall/knn-vc)
- [`models/rvc/PROVENANCE.md`](models/rvc/PROVENANCE.md) — export par [`tools/rvc/export_rvc.py`](tools/rvc/export_rvc.py)
  depuis les poids publiés du [RVC-Project](https://github.com/RVC-Project/Retrieval-based-Voice-Conversion-WebUI)

Place-les dans `models/knnvc`, `models/rvc` et `models/voices` à côté de l'exécutable.
Sans eux, le mode DSP et le débruitage fonctionnent quand même.

Ne t'en sers pas pour te faire passer pour quelqu'un d'autre.

## Licence

Code : [MIT](../LICENSE). Modèles et voix : voir leurs fichiers PROVENANCE.
