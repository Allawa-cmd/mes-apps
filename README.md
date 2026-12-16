# Mes apps

> A collection of open-source apps I built for Windows, Android, the browser and Minecraft: video downloading, PC gaming optimization, audio routing, real-time voice changing, peer-to-peer media sharing, a porn blocker for Android and a co-op horror mod. Each folder is a standalone project with its own README.

Toutes mes applis, réunies dans un seul dépôt. Chaque dossier est un projet indépendant, avec son README
(installation, utilisation, compilation).

| Projet | Plateforme | Ce que ça fait | Techno |
|---|---|---|---|
| [**Focus**](focus/) | Android | Bloque le porno sur tout le téléphone : filtre réseau, recherche sûre forcée, IA sur le téléphone qui floute la nudité dans toutes les applis, verrou anti-désinstallation | Kotlin, Jetpack Compose, ONNX Runtime |
| [**Video Downloader**](video-downloader/) | Edge / Brave / Chrome | Détecte les vidéos d'une page et les télécharge en meilleure qualité, en parallèle (MP4, HLS, DASH, directs), avec un compagnon yt-dlp | JavaScript (Manifest V3), Node.js |
| [**BoostDrop**](boostdrop/) | Windows | Optimise un PC de jeu sans rien casser, avec point de restauration et avant / après mesuré, plus un booster de jeu | Tauri 2, Rust |
| [**VoixElle**](voice-changer/) | Windows | Modificateur de voix en temps réel (voix féminine) : DSP, débruitage neuronal, conversion de voix IA en local | Rust, egui, ONNX Runtime |
| [**CinéDuo**](cineduo/) | Windows | Partage tes films et séries avec un pote, de PC à PC, sans serveur | Tauri 2, Rust, mpv |
| [**MicDuo**](micduo/) | Windows | Mélange ton micro et le son d'une seule appli en un micro virtuel pour Discord | Rust |
| [**YT Downloader**](yt-downloader/) | Windows | Interface simple pour yt-dlp : vidéo ou MP3, qualité, playlists | Python, CustomTkinter |
| [**Discord-Opti**](discord-opti/) | Windows | Script et guide pour alléger Discord (caches, démarrage, réglages qui baissent la RAM) | PowerShell |
| [**Copie Conforme**](copie-conforme/) | Minecraft (NeoForge 1.21.1) | Mod d'horreur en coop : une créature qui copie les mobs, tes potes puis toi ; histoire, 12 frayeurs, santé mentale, 3 boss | Java, GeckoLib |

## Contribuer

Les issues et les pull requests sont les bienvenues. Indique le dossier du projet dans le titre,
par exemple `[focus] le flou ne s'affiche pas sur Android 14`.

## Licence

Code sous licence [MIT](LICENSE), sauf mention contraire dans un dossier. Les modèles d'IA et outils tiers
(NudeNet, InsightFace, kNN-VC, RVC, mpv, mux.js…) gardent leur propre licence et ne sont pas inclus quand
leur licence l'interdit : voir le README de chaque projet.
