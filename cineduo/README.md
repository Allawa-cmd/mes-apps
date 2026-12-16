# CinéDuo

> Share your own movie and TV library with a friend, directly PC to PC (peer-to-peer, no server). Tauri 2 + Rust.

Partage tes films et séries **à toi** avec un pote, directement de PC à PC, sans serveur ni compte.

## Ce qu'il fait

- **Connexion par code** : ton pote copie son code (`CD1-…`), tu le colles une fois, et vos deux applis se
  retrouvent toutes seules ensuite (connexion pair-à-pair chiffrée).
- **Téléchargement** d'un film ou d'une série entière depuis la vidéothèque de ton pote, avec reprise
  automatique si la connexion coupe.
- **Lecteur intégré** (mpv) : VF/VO, sous-titres, reprise de lecture, épisode suivant automatique.
- **Glisser-déposer** de tes propres vidéos pour les partager.

Guide utilisateur : [`Guide.txt`](Guide.txt).

## Compiler

Prérequis : [Rust](https://rustup.rs), [Node.js](https://nodejs.org), Windows.
Le lecteur utilise [mpv](https://mpv.io) : place `mpv.exe` (et ses DLL) dans `src-tauri/mpv/` avant de compiler.

```powershell
npm install
npm run build
```

À n'utiliser que pour des vidéos que tu as le droit de partager.

## Licence

[MIT](../LICENSE)
