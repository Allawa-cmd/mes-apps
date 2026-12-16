# YT Downloader

> Minimal dark desktop GUI for yt-dlp (video or MP3, quality picker, playlists). Python + CustomTkinter.

Petite appli Windows pour télécharger des vidéos YouTube (et tous les sites gérés par yt-dlp) en vidéo
ou en MP3, en un clic.

## Ce qu'il fait

- Mode **Vidéo** ou **Audio (MP3)**.
- Qualité : Meilleure, 1080p ou 720p.
- Playlists entières (case à cocher).
- Barre de progression, dossier de sortie au choix, réglages mémorisés.

## Installer

```powershell
winget install yt-dlp.yt-dlp
pip install customtkinter
```

Puis double-clique sur `YT Downloader.pyw`. Les réglages sont gardés dans `settings.json`.

Télécharge uniquement des vidéos que tu as le droit de conserver.

## Licence

[MIT](../LICENSE)
