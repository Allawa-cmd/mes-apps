# Copie Conforme (EN : *True Copy*)

Mod d'horreur pour Minecraft **NeoForge 1.21.1**, à jouer et filmer entre 2 et 4 potes (marche aussi en solo).
Brief validé le 2026-11-08.

## Le jeu en une partie

Vous lancez une partie à 3. Cinq minutes, rien. Puis une pioche répond à la tienne au fond d'une grotte. Le 2e jour,
une vache vous fixe sans bouger. Vous trouvez la cabane du Disparu : son journal parle d'une chose qui copie. Le 3e jour,
ton pote t'écrit « viens voir, j'ai trouvé un truc »… alors qu'il est à côté de toi, et sa voix t'appelle depuis la mine.
Le 4e jour, la traque commence : dans le noir, seule la lumière le tient à distance, et la Lanterne de vérité montre sa
vraie forme étirée. Vous récupérez les 3 Empreintes (cabane, village, mine), vous passez dans la Copie — votre monde,
mais faux — et vous le scellez. De retour chez vous… un détail cloche.

## Décisions

| Sujet | Choix |
|---|---|
| But | Jouer et filmer entre potes ; publication Modrinth plus tard |
| Version | NeoForge 1.21.1, Java 21 ; shaders Hysteria via Iris + Sodium |
| Joueurs | 2 à 4 (solo possible) |
| Forme | Monde de survie hanté pendant quelques jours, puis dimension finale ; 2 à 3 h |
| Monstre | L'Imitateur, invincible jusqu'au final ; copie mobs → potes → toi |
| Repérage | Détails qui clochent (pseudo avec une lettre en trop, pas de bruit de pas, mauvais objet en main) + Lanterne de vérité |
| Vraie forme | Silhouette étirée, pixel, animée (GeckoLib) ; porte la skin du joueur copié |
| Menaces mineures | Copies ratées (vache, cochon, villageois) : fixent, suivent, préviennent l'Imitateur |
| Mort | On réapparaît, mais l'Imitateur obtient la copie parfaite (sans défaut) |
| Rythme | Signe vers 5 min, apparitions jour 2, joueurs copiés jour 3, traque jour 4 (réglable) |
| Ambiance | Noir total la nuit et sous terre ; la lumière posée (≥ 11) le repousse |
| Sons | ElevenLabs (effets, grésillement VHS, voix chuchotées v3), refaits le 2026-11-08 ; seule la lanterne est synthétisée |
| Jumpscare | Image d'horreur réaliste générée avec ChatGPT, animée en jeu (zoom, tremblement, décalage de couleurs) |
| Modèle | Vraie forme refaite (mâchoire qui se décroche, gueule et dents, griffes, couche de corruption sur la skin copiée) ; projet Blockbench dans `tools/art/imitator.bbmodel` |
| Voix | Simple Voice Chat : bouts de voix gardés en mémoire vive seulement, rejoués par l'Imitateur |
| 4e mur | Faux messages, faux « X a rejoint », titre de fenêtre, fausse déconnexion — dosé, désactivable |
| Tournage | Commandes réservées à l'hôte (`/copie scene …`) |
| Langues | Français + anglais |
| Lieux | Posés par le mod au 1er démarrage du monde : cabane à 180–260 blocs du spawn, mine à 300–450 blocs, vrai village le plus proche (≤ ~640 blocs) sinon hameau construit ; coordonnées dans la note et le journal |
| Village | Les villageois sont des copies (fixent, avancent quand on ne regarde pas, refusent le commerce) ; sonner la cloche les révèle |
| Mine | Prendre l'Empreinte éteint toutes les torches, puis traque jusqu'à la lanterne au pied de l'échelle |
| Autel | 3 Empreintes posées → cliffhanger : l'autel s'allume, le monde tremble, « Merci… vous m'avez ouvert », nuit, traque générale, cadre de portail inactif (s'ouvre à l'étape 3) |
| La Copie | Dimension au même terrain que votre monde (même graine) : cabane recopiée en miroir, bases et spawn recopiés de travers (torches froides, portes ouvertes, lits disparus, panneaux à l'envers), animaux figés qui fixent, copies immobiles de vous ; ciel gris sans soleil, brouillard ; loin de vos lieux, le monde est gris puis vide |
| Portail | Le cadre s'ouvre en l'éclairant avec la Lanterne de vérité (3 s) |
| Final | Au spawn de la Copie, l'Imitateur a votre visage ; mortel seulement dans la lumière (lanterne posée, ou faisceau de la Lanterne) ; 3 phases (votre visage, doubles dont un seul est vrai, vraie forme qui éteint les lumières) ; à sa mort la Copie s'effondre, course jusqu'au portail |
| Fin | Retour à l'aube, générique ; twist : un joueur tiré au sort garde un pseudo avec une lettre en trop (chat, liste) et ses pas sont muets pour les autres. Ensuite, calme, avec de très rares signes |
| Livraison | 3 étapes jouables |

Écarté : pack Horror MC (on garde seulement le shader), Forge 1.20.1 et 26.x, gore, monstre tuable, spectateur à la mort,
2e créature, sons IA payants, map scénarisée.

## Étapes

1. **L'Imitateur dans votre monde** (fait, v0.1.0) : phases, copies (mobs, potes, toi), copies ratées, vraie forme,
   noir total, sons, voix, 4e mur, commandes, options, Lanterne de vérité (fabricable en attendant l'étape 2).
2. **Les 3 lieux et l'histoire** (fait, v0.2.0) : note déchirée de Leo donnée à chaque joueur, cabane du Disparu
   (journal sur le lutrin, Lanterne de vérité dans le coffre, cave avec l'autel et la 1re Empreinte), faux « Leo » qui
   attire vers la cabane, village de copies et sa cloche, mine qui répond (écho, voix, noir total + traque), autel et
   finale cliffhanger. Chaque Empreinte ramassée fait monter la phase (1, 2, 3) ; l'autel rempli impose la traque.
3. **La Copie et la fin** (fait, v1.0.0) : portail ouvert à la Lanterne, dimension « la Copie » (votre monde recopié de
   travers, puis gris, puis vide), combat final dans la lumière, effondrement et course au portail, générique, twist,
   calme après la fin, `.mrpack` final.

4. **Les 12 frayeurs** (v1.1.0, choisies dans « Cent frayeurs ») : un monstre par frayeur, chacun avec son modèle
   animé (GeckoLib), ses sons (ElevenLabs) et son screamer (image ChatGPT ; à défaut, son modèle 3D qui se jette
   sur l'écran). L'Imitateur reste le méchant principal de l'histoire, mais n'apparaît plus dans ces frayeurs.
   - **L'Arbre qui sourit** : un vrai arbre près de vous (il disparaît du monde : c'était lui) ; approchez, la 2e bûche
     se retourne (yeux, sourire), six racines en pattes d'araignée, course en zigzag, il vous soulève devant son
     visage, screamer. Craint le feu (torche, briquet) et la hache ; la Lanterne fait trembler ses feuilles.
   - **Le Puits qui regarde — la Noyée** : fixez l'eau d'un puits, elle apparaît dessous ; ses cheveux s'écartent,
     elle grimpe aux parois, rampe vers vous et vous saute dessus. Le hameau de l'histoire a un puits.
   - **Le Grand Mince** : silhouette de 6 blocs au bord du brouillard, disparaît quand on la fixe ; la 3e fois, il est
     accroupi contre votre fenêtre.
   - **La Chose sous la glace — le Gelé** : sur un lac gelé, il vous suit dessous, frappe, plaque ses mains, la glace
     se fissure puis cède et il vous tire au fond.
   - **La Prise au visage — l'Affamé** : il surgit du noir, vous attrape, vous soulève jusqu'à sa tête (caméra forcée),
     sa mâchoire se décroche jusqu'à la poitrine, puis il vous jette. La lumière forte l'arrête.
   - **La Marionnette — le Marionnettiste** : des fils partent de ses doigts jusqu'à votre tête et votre caméra se
     tourne toute seule vers lui ; sa tête se casse sur le côté, sa mâchoire de pantin tombe, il se jette sur vous.
   - **L'Inventaire vivant — le Creux** : votre personnage se retourne, c'est un Creux (un trou plein de dents à la
     place du visage) ; des yeux dans toutes les cases, la fenêtre s'ouvre comme une gueule, screamer.
   - **La Fausse mort** : faux écran « X a été copié » ; après « Réapparaître », le monde est en miroir une minute.
   - **La Capture hantée** : parfois, une capture F2 garde une silhouette ou un visage qui n'était pas là.
   - **Le Traître** : 30 secondes, un joueur voit tous les autres comme des Creux.
   - **Leo frappe à la porte — le Disparu** : la nuit, Leo supplie qu'on lui ouvre ; si on ouvre, il est dos tourné,
     sa tête se retourne à l'envers et son cou s'étire… ou il n'y a personne : il est déjà derrière vous.
   - **La Vidéo trouvée** : une vieille télé apparue derrière vous repasse ce que vous avez vu ces 10 dernières
     minutes, puis le direct.

5. **La santé mentale** (v1.1.0) : une jauge (cerveau + barre au-dessus de la faim, en survie). Elle baisse dans le
   noir, la nuit dehors, seul, dans la Copie, près des monstres et à chaque screamer (-12) ; elle remonte à la lumière,
   en plein jour, près des autres joueurs et en mangeant. Sous 45 : chuchotements, pas dans le dos, battements de cœur ;
   sous 40 : l'écran s'assombrit ; sous 25 : le monde tangue, grésillements ; sous 60 les frayeurs arrivent plus souvent
   (jusqu'à deux fois plus à 0). Sauvegardée avec le joueur, remontée à 60 après une mort. `/copie sanity <joueurs> [0-100]`.

6. **Les attaques visibles et les boss d'horreur** (v1.2.0) : chaque monstre a son attaque animée, vue par tous les
   joueurs (l'Arbre tient sa victime dans ses pattes d'araignée, l'Affamé la soulève, la Noyée la tire sous l'eau…).
   Trois boss, chacun dans son arène construite dans le ciel (les joueurs proches y sont emmenés, puis ramenés) :
   - **La Mère des copies** (caverne de chair) : elle accouche de copies ratées et écrase ce qui approche ; phase 2,
     ses tentacules traînent un joueur jusqu'à sa gueule ; phase 3, elle hurle, disparaît dans le noir et imite vos
     voix : seule la Lanterne la montre et la rend vulnérable.
   - **Le Roi-Arbre** (forêt morte) : racines qui jaillissent sous vos pieds ; phase 2, il se dresse sur six pattes,
     charge, griffe, attrape un joueur et le monte jusqu'à sa bouche ; phase 3, il fait pousser des arbres qui
     sourient et se régénère, sauf s'il brûle (feu ×3, hache ×2, briquet ou torche en clic droit pour l'enflammer).
   - **Le Marionnettiste géant** (théâtre) : suspendu dans les cintres, il fait danser des pantins ; seules les flèches
     le touchent (un arc est donné en entrant) ; phase 2, ses fils prennent votre caméra et vous attirent ; phase 3, il
     descend sur scène et frappe plus vite.
   En survie, sans commande : chaque boss s'invoque avec un objet fabriqué (clic droit la nuit ou sous terre, dans
   l'Overworld, ciel libre au-dessus) ; les recettes sont dans le livre dès l'arrivée :
   - **Œil de la Mère** : œil de l'Ender au centre, 4 yeux d'araignée fermentés, 4 chairs putréfiées.
   - **Gland pourri** : pousse de chêne noir au centre, 4 toiles d'araignée, 4 blocs d'os.
   - **Croix du marionnettiste** : citrouille sculptée, support d'armure, 2 bâtons, 5 ficelles.
   Butin pour chaque joueur présent : 4 à 6 diamants, un totem d'immortalité, 3 tisanes, santé mentale à 100.
   **Tisane de camomille** (bol + marguerite + sucre) : +35 de santé mentale, rend le bol.
   L'arène se met plus haut si le ciel n'est pas vide (elle n'efface jamais une construction) et se referme si le
   serveur s'arrête en plein combat. `/copie boss <mere|roi|marionnettiste>` reste pour les tests.

## Réussi si

- Vraie peur entre potes : au moins une vraie frayeur par session, des moments « c'est toi ? ».
- Fluide avec Iris + Hysteria, sans bug d'affichage.
- Aventure finie en 2 à 3 h sans blocage ni crash (étape 3).
- Vraie forme bien modélisée et animée.

## Jouer

- Importer `dist/Copie-Conforme-<version>.mrpack` dans l'application Modrinth (une instance prête, shaders compris).
- Vocal en jeu : celui qui héberge doit être joignable par les autres (VPN gratuit type Radmin VPN / Tailscale, ou serveur
  avec le port UDP 24454 de Simple Voice Chat ouvert). Sans ça, tout marche sauf l'imitation des voix.

### Commandes (hôte ou opérateur, invisibles pour les autres)

`/copie scene <type> [joueurs]` — types : `stare`, `mining`, `footsteps`, `door`, `drone`, `whisper`, `failed_copy`,
`mob_copy`, `knock`, `fake_friend`, `double`, `fake_chat`, `lure`, `path`, `voice`, `fake_join`, `title`, `stalk`,
`hunt`, `snuff`, `reveal_close`, `disconnect`, `showcase`, `showcase_raw`, `jumpscare`, `glitch`, `toast`.
Les 12 frayeurs : `tree`, `tall`, `leo`, `puppet`, `inventory` (arme l'inventaire pour la prochaine ouverture), `tv`,
`fake_death`, `traitor`, `affame` (l'Affamé surgit du noir), `ice` (debout sur un lac gelé), `well` (près d'un
puits), `grab` (l'Affamé vous attrape tout de suite), `screenshot` (la prochaine capture F2 sera hantée).

`/copie phase <0-3|auto>`, `/copie pause`, `/copie resume`, `/copie reset`, `/copie status`. Scène de l'histoire :
`disparu` (un faux « Leo » qui attire vers la cabane).

`/copie story status` (lieux et étapes franchies), `/copie story tp <cabin|cabin_inside|cellar|imprint_cabin|village|bell|mine|mine_chamber|imprint_mine|portal>`,
`/copie story ring` (sonner la cloche du village), `/copie story altar fill` (lancer la finale),
`/copie story give <cabin|village|mine|all|note|journal>`, `/copie story reset` (étapes à zéro, les lieux restent).

Étape 3 : `/copie story portal` (ouvrir le passage), `/copie story tp <copie|copie_inside|arena|copie_edge|collapse_view>`,
`/copie story boss` (le faire apparaître), `/copie story boss phase <2|3>`, `/copie story boss kill`,
`/copie story collapse`, `/copie story end` (retour, générique, twist), `/copie story credits`,
`/copie story twist <joueur|clear>`.

Boss d'horreur : `/copie boss <mere|roi|marionnettiste>` ; santé mentale : `/copie sanity <joueurs> [0-100]`.

### Options

Menu Mods → Copie Conforme → Config : fréquence, rythme, jours des phases, 4e mur, voix, jumpscares, torches,
lumière en main, hanter en créatif ; côté joueur : obscurité (normale / sombre / noir total), effets d'écran, 4e mur.

## Développement

- Java : un JDK 21 (définir `JAVA_HOME` avant `./gradlew`).
- `./gradlew build` → `build/libs/copieconforme-<version>.jar` ; `python tools/make_mrpack.py` → `dist/…mrpack`.
- `./gradlew runClient` pour jouer en dev ; `./gradlew runClientTest` = test automatique solo (captures dans
  `run/screenshots/cc_*.png`, journal `run/autotest.log`) ; `runClientStory` = test automatique de l'histoire
  (captures `cc_s*.png`) ; `runClientFinale` = test automatique du final (captures `cc_f*.png`) ;
  `runClientFrights` = test automatique des 12 frayeurs dans une arène construite dans le ciel (captures `cc_t*`, `cc_m*`,
  `cc_p*`, `cc_i*`, `cc_w*`, `cc_v*`, `cc_h*`, `cc_d*`, `cc_l*`, `cc_g*`, `cc_x*`, `cc_a*`) ; `runClientMobs` = vitrine des
  monstres, chacun dans chacune de ses animations (captures `cc_z*`) ;
  `runClientHost` puis `runClientJoin` = test à deux.
- Shaders en dev : Sodium et Iris doivent être posés dans `run/mods` (pas sur le classpath), Hysteria dans
  `run/shaderpacks`, et `run/config/iris.properties` avec `enableShaders=true` + `shaderPack=<fichier>`.
- Vérifié le 2026-11-08 : test solo complet, test à deux (visibilité par joueur), test avec Iris + Sodium + Hysteria.
- Étape 2 vérifiée le 2026-11-08 avec `runClientStory` : parcours complet sans erreur, une fois avec un vrai village
  réutilisé et une fois avec le hameau construit ; le test solo de l'étape 1 passe toujours. Pas encore testée à
  plusieurs ni avec les shaders.
- Étape 3 vérifiée le 2026-11-08 avec `runClientFinale` : la Lanterne ouvre le portail, passage aller et retour,
  cabane en miroir, zone grise puis vide, copies immobiles, boss en 3 phases, effondrement, aube, générique et twist
  (pseudo « Deev » dans le chat et la liste). Les tests de l'étape 1 et de l'histoire passent toujours. Final aussi
  vérifié avec Iris + Hysteria (sans plantage, Copie grise et brumeuse). Pas encore testé à plusieurs.
- La Copie : dimension `copieconforme:la_copie` (`data/copieconforme/dimension*`), générateur `copieconforme:copie`
  (même terrain que le monde, gris puis vide loin des lieux), ciel et brouillard dans `CopieSkyEffects`.
  Hysteria calcule son ciel d'après l'heure et la pluie : l'heure fixe est l'après-midi (9000) et le client fait
  croire à un temps couvert (pluie invisible et muette) pour un gris diffus ; sans shaders, `Darkness` garde une
  pénombre fixe dans la Copie.
- Monstres des frayeurs : un script par monstre (`tools/make_noyee.py`, `make_gele.py`, `make_marionnettiste.py`,
  `make_disparu.py`, `make_affame.py`, `make_creux.py`, `make_tall.py`) qui écrit modèle, animations et textures ;
  `tools/geo_preview.py <nom> [--anim …]` en fait un aperçu PNG sans lancer le jeu. Screamers : images ChatGPT dans
  `textures/gui/jumpscare_<monstre>.png` (sinon le modèle 3D du monstre sert de screamer).
- Ressources régénérables : `tools/make_textures.py`, `tools/make_model.py` (le `.geo.json` s'ouvre dans Blockbench),
  `tools/make_sounds_eleven.py` (clé dans `.env` : `ELEVENLABS_API_KEY=…`, fichier hors git ; MP3 bruts en cache dans
  `build/eleven/`), `tools/make_sounds.py` (glitch et lanterne seulement).
- ElevenLabs gratuit : sons en principe réservés à un usage non commercial avec mention d'ElevenLabs. À vérifier avant
  de publier (surtout avec la rémunération Modrinth) ; sinon régénérer sur un forfait payant.
- Les 12 frayeurs et leurs monstres vérifiés le 2026-11-08 : vitrine `runClientMobs`, test complet `runClientFrights` sans et avec Iris + Hysteria (la télé copie ses images dans une vraie texture pour les shaders), test à deux (`runClientHost` + `runClientJoin`) : le Traître voit son ami en Creux.
- Shaders en dev : les jars Sodium/Iris attendent dans `run/mods-shaders/` ; les remettre dans `run/mods/` pour tester avec Hysteria.
- Boss vérifiés le 2026-11-08 avec `runClientBoss` (arène, phases, prises, mort, retour à la place d'origine). Modèles : `tools/make_mere.py`, `make_roi_arbre.py`, `make_marionnettiste_geant.py`.
- Survie vérifiée le 2026-11-08 avec `runClientSurvie` : recettes connues, refus en plein jour, invocation de nuit par l'objet, second boss refusé pendant un combat, butin, retour, tisane.
