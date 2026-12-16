# Video Downloader

> Chromium extension (Edge/Brave/Chrome) that detects videos on any page and downloads them in best quality with parallel connections: MP4, HLS (incl. AES-128), DASH audio+video merge, live HLS recording, plus a yt-dlp native-messaging companion.

Extension pour Edge, Brave et Chrome qui détecte les vidéos d'une page et les télécharge en
**meilleure qualité**, avec **plusieurs connexions en parallèle**. Gratuite, sans limite, sans compte.

## Ce qu'elle sait faire

| Type de vidéo | Comment |
| --- | --- |
| Fichiers MP4 / WebM / MP3… | Téléchargés en 8 morceaux en parallèle (réglable jusqu'à 16) |
| Flux **HLS** (`.m3u8`) | Meilleure qualité choisie d'office, segments en parallèle, conversion en **MP4** |
| Flux **DASH** (`.mpd`) | Meilleure vidéo + meilleur audio, **fusionnés en un seul MP4** |
| Audio séparé de la vidéo | Fusionné automatiquement dans le navigateur |
| HLS chiffré AES-128 | Déchiffré automatiquement |
| **Directs** HLS | Bouton « Enregistrer », puis « Arrêter et enregistrer » |
| **YouTube**, X, TikTok, Instagram… | Bouton **yt-dlp** (jusqu'à la 4K), via le compagnon ci-dessous |

Les fichiers arrivent dans ton dossier **Téléchargements**, nommés d'après le titre de la page
(ex. `Ma vidéo [1080p].mp4`).

## Installation de l'extension

1. Ouvre `edge://extensions` (ou `brave://extensions`, ou `chrome://extensions`).
2. Active le **Mode développeur** (interrupteur en bas à gauche dans Edge, en haut à droite ailleurs).
3. Clique sur **Charger l'extension décompressée** et choisis le dossier `extension`.
4. Épingle l'icône dans la barre d'outils (icône puzzle → épingle).

Ne déplace pas et ne supprime pas le dossier `extension` ensuite : le navigateur le lit directement.

## Compagnon yt-dlp (YouTube et sites protégés)

Pour l'installer :

1. Installe les outils : `winget install OpenJS.NodeJS.LTS` puis `winget install yt-dlp.yt-dlp`
   (cela installe aussi ffmpeg).
2. Double-clique sur `companion\installer.bat`.
3. Recharge l'extension.

Si tu déplaces le dossier `companion`, relance `installer.bat`. Pour l'enlever : `desinstaller.bat`.

YouTube change souvent : si un téléchargement YouTube échoue, mets yt-dlp à jour avec
`winget upgrade yt-dlp.yt-dlp`.

## Utilisation

1. Ouvre la page et **lance la lecture** de la vidéo (c'est là qu'elle est détectée).
2. Le badge sur l'icône indique le nombre de vidéos trouvées : clique dessus.
3. Choisis la qualité (★ = la meilleure, sélectionnée d'office) puis **Télécharger**.
4. Sur YouTube, utilise plutôt les boutons **yt-dlp** : *Meilleure qualité*, *MP4 compatible*
   (H.264, lisible partout) ou *MP3*.

Réglages (roue dentée) : nombre de connexions parallèles, demander où enregistrer, taille minimale
des fichiers détectés (pour masquer les petites pubs).

## Limites

- **DRM** (Netflix, Disney+, Prime Video, Canal+, Spotify…) : impossible, l'extension l'indique.
- Directs DASH : non pris en charge (les directs HLS fonctionnent).
- Flux en HEVC ou avec son AC-3 : enregistrés en `.ts` au lieu de `.mp4` (lisibles dans VLC).

Télécharge uniquement des vidéos que tu as le droit de conserver.

## Structure

```
extension/        l'extension (à charger dans le navigateur)
  background.js   détection des vidéos, gestion des téléchargements
  offscreen.js    moteur : connexions parallèles, HLS, DASH, AES-128, assemblage MP4
  lib/            parseurs HLS/DASH, assembleur MP4, mux.js (conversion TS → MP4, licence Apache-2.0)
  popup.*         l'interface
companion/        pont natif vers yt-dlp + ffmpeg
```
