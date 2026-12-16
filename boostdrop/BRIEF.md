# BoostDrop : brief validé

**But :** rendre plus rapide le PC de jeu Windows 10/11 d'un pote, sans rien casser, et le prouver par un vrai avant / après.

**Stack :** Tauri 2 (moteur Rust, interface HTML/CSS/JS sans framework), installeur NSIS en français (~5 Mo), même look que GameDrop (sombre, orange #f0a03c, barre latérale).

## Parcours

1. Accueil : score sur 100, jauges en direct (processeur, RAM, disque, espace libre), gros bouton « Analyser ».
2. Analyse (lecture seule) puis liste par familles, lignes décochables :
   - **Réglages jeu** : mode d'alimentation (max sur secteur, normal sur batterie), Mode Jeu, enregistrement Xbox coupé, priorité aux jeux, souris sans accélération, animations allégées mais texte lisible.
   - **Démarrage et arrière-plan** : programmes inutiles au démarrage cochés (Discord, Steam et pilotes décochés), applis préinstallées désinstallées (on garde Xbox, Store, Calculatrice, Photos), OneDrive seulement retiré du démarrage, services inutiles.
   - **Nettoyage** : temporaires, restes de mises à jour, rapports de plantage, caches des navigateurs, corbeille.
   - **Pistage et pubs** : télémétrie, identifiant publicitaire, suggestions, recherche Bing, Copilot.
   - **Réseau** : réglages sûrs uniquement (pas de changement de DNS).
3. « Optimiser » : point de restauration d'abord, puis application. Chaque réglage reste annulable dans l'Historique.
4. Redémarrer maintenant ou plus tard. BoostDrop se rouvre une fois après le redémarrage pour mesurer l'avant / après : temps de démarrage, RAM en fond, programmes en fond, services, programmes au démarrage, espace libre.
5. Historique : annuler ligne par ligne, « Tout remettre comme avant », bouton « Réinstaller » (Store) pour les applis.

## Autres écrans

- **Booster de jeu** : jeux détectés (Steam, Epic, Riot, Roblox, Minecraft, Ubisoft, GOG, ajout manuel). « Jouer boosté » ferme une liste modifiable (navigateurs, OneDrive, Teams, launchers inutiles, mises à jour ; garde Discord, OBS, Spotify), lance le jeu en priorité haute et rouvre tout à la sortie. Rien ne tourne en fond le reste du temps.
- **Conseils par jeu** : réglages conseillés selon la carte graphique. Conseils seulement, aucun fichier de jeu modifié.
- **Santé du PC** : pièce exacte à acheter et prix indicatif, sans liens de boutique. Pilote graphique ancien : avertissement et bouton vers le site officiel.
- **Outils** : Réparer Windows (DISM + SFC), Optimiser le disque, nettoyage automatique chaque dimanche (tâche planifiée), restauration du système.

## Règles

- Ne jamais toucher à Windows Defender ni aux mises à jour de sécurité.
- SmartScreen : on accepte l'avertissement, guide fourni (Guide-installation.txt).

## Critères de réussite

1. Gains visibles dans l'avant / après après redémarrage.
2. « Tout remettre comme avant » remet le PC comme avant, sans bug.
3. « Jouer boosté » lance le jeu, ferme le superflu et le rouvre à la sortie.

## Développement

- `npm run dev` : appli en mode dev sans demande de droits admin (`--no-elevate`).
- `npm run build` : installeur dans `src-tauri/target/release/bundle/nsis/`.
- `cargo build --example bdcli` puis `src-tauri/target/debug/examples/bdcli.exe` : outil de test en ligne de commande (analyze, health, games, apply, undo, undo-all, boost-test…). Il n'est pas livré.
- `ui/dev-mock.js` : fausses données pour prévisualiser l'interface dans un navigateur (`?after`, `?rpfail`, `?limited`, `?fresh`, `?news`, `?fail`, `?warn`). Inactif dans l'appli.
- État : `C:\ProgramData\BoostDrop\etat.json` et `historique.json`.
