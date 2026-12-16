# Copie Conforme (*True Copy*)

> Co-op horror mod for Minecraft **NeoForge 1.21.1** (2–4 players, solo works too). A creature that copies mobs, then your friends, then you. Story campaign, 12 scripted scares, sanity system, 3 horror bosses. French + English.

Mod d'horreur à jouer (et filmer) entre potes. Cinq minutes, rien. Puis une pioche répond à la tienne au fond
d'une grotte. Le 2e jour, une vache vous fixe sans bouger. Le 3e jour, ton pote t'écrit « viens voir »… alors
qu'il est à côté de toi. Le 4e jour, la traque commence.

## Contenu

- **L'Imitateur** : copie les mobs, puis les joueurs (pseudo avec une lettre en trop, pas de bruit de pas…),
  rejoue vos voix via Simple Voice Chat, vraie forme animée (GeckoLib). Seule la **Lanterne de vérité** le révèle.
- **Histoire** (2 à 3 h) : cabane du Disparu, village de copies, mine, 3 Empreintes, dimension « la Copie »,
  combat final, générique et twist.
- **12 frayeurs** avec monstres animés et screamers (l'Arbre qui sourit, la Noyée, le Gelé, l'Affamé,
  le Marionnettiste, le Creux…).
- **Santé mentale** : jauge qui baisse dans le noir et seul, effets d'écran et sons qui montent.
- **3 boss d'horreur** dans leurs arènes (la Mère des copies, le Roi-Arbre, le Marionnettiste géant),
  invocables en survie.
- **4e mur** (faux messages, fausses connexions, fausse déconnexion), dosé et désactivable.
- Commandes `/copie …` réservées à l'hôte pour le tournage, et options complètes dans le menu Mods.

Le détail complet (décisions, étapes, commandes, options) est dans [`BRIEF.md`](BRIEF.md).

## Compiler

Prérequis : JDK 21.

```bash
./gradlew build                 # build/libs/copieconforme-<version>.jar
python tools/make_mrpack.py     # dist/Copie-Conforme-<version>.mrpack (instance Modrinth prête)
./gradlew runClient             # jouer en dev
```

Tests automatiques : `runClientTest`, `runClientStory`, `runClientFinale`, `runClientFrights`, `runClientMobs`,
`runClientHost` + `runClientJoin` (voir `BRIEF.md`).

Les scripts `tools/make_*.py` génèrent modèles, textures et sons ; `make_sounds_eleven.py` lit une clé
ElevenLabs dans un fichier `.env` local (jamais versionné).

## Licence

Code : [MIT](../LICENSE).
