# BoostDrop

> Windows 10/11 gaming PC optimizer with a measured before/after. Tauri 2 (Rust) + plain HTML/CSS/JS.

Rend un PC de jeu Windows plus rapide **sans rien casser**, et le prouve par un vrai avant / après.

## Ce qu'il fait

- **Accueil** : score sur 100 et jauges en direct (processeur, RAM, disque, espace libre).
- **Analyse** (lecture seule, ~20 s) puis liste de réglages par famille, chaque ligne décochable :
  réglages jeu (alimentation, Mode Jeu, enregistrement Xbox, accélération souris…), programmes au démarrage,
  applis préinstallées, nettoyage.
- **Optimiser** : crée d'abord un **point de restauration Windows**, applique, puis mesure l'avant / après
  au redémarrage (temps de démarrage, RAM…).
- **Booster de jeu** : « Jouer boosté » ferme navigateurs, OneDrive et launchers inutiles, lance le jeu en
  priorité haute et rouvre tout à la sortie. Discord, OBS et Spotify restent ouverts.
- **Conseils** de réglages en jeu selon ta carte graphique.

Guide utilisateur complet : [`Guide-installation.txt`](Guide-installation.txt).

## Compiler

Prérequis : [Rust](https://rustup.rs), [Node.js](https://nodejs.org), Windows 10/11.

```powershell
npm install
npm run build   # installeur NSIS dans src-tauri/target/release/bundle/nsis
```

Mode développement : `npm run dev`.

## Licence

[MIT](../LICENSE)
