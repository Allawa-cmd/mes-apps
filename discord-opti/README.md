# Discord allégé

> Script + guide to make the Discord desktop client lighter on Windows (cache cleanup, no autostart, settings that actually lower RAM), without touching Discord's code.

## 1. Le script (double-clic sur `Optimiser Discord.bat`, hors appel)

- Ferme Discord, vide les caches, les logs et les vieux crash dumps (~660 Mo), puis le relance.
- Retire le lancement automatique avec Windows. Pour le remettre : Paramètres > Paramètres Windows > « Ouvrir Discord ».
- Ne touche ni à ta connexion ni à tes réglages.
- À relancer de temps en temps : les caches se remplissent à nouveau.

## 2. Les réglages dans Discord (c'est là que la RAM baisse vraiment)

Dans Paramètres utilisateur (la roue dentée en bas à gauche) :

| Où | Quoi |
|---|---|
| Superposition de jeu | Désactiver la superposition en jeu |
| Confidentialité des activités | Désactiver le partage de ton activité (Discord arrête de scanner tes jeux en boucle) |
| Accessibilité | Activer « Réduire les animations », désactiver les GIF / émojis animés, autocollants : « Jamais » |
| Texte et images | Désactiver les intégrations et les aperçus de liens |
| Langue | Désactiver la vérification orthographique |
| Voix et vidéo | Si ton micro passe déjà par NVIDIA Broadcast : Suppression de bruit sur « Aucune » (pas de double traitement) |
| Paramètres Windows | Laisser « Réduire dans la zone de notification » activé, sinon fermer la fenêtre coupe le vocal |

## 3. Les habitudes qui comptent le plus

- **Quitte les serveurs où tu ne vas jamais** : Discord charge les données de tous tes serveurs en mémoire.
- **Quand t'as fini de parler, quitte Discord pour de bon** : clic droit sur l'icône près de l'horloge > « Quitter Discord ». La croix le garde ouvert en arrière-plan.

## Pourquoi on ne modifie pas le code de Discord

- L'interface (la partie qui prend ~650 Mo) est téléchargée depuis les serveurs de Discord à chaque lancement : elle n'est pas sur ton PC.
- Modifier les fichiers du client est interdit par les conditions d'utilisation de Discord, et ton compte risque un ban.
- Discord se met à jour presque tous les jours et écrase toute modification.
