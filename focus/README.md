# Focus

> Android app that blocks porn system-wide: local DNS/VPN filter + Cloudflare Family, forced SafeSearch, and an on-device AI (NudeNet + face gender model, ONNX Runtime) that blurs nudity in every app, with a strong anti-uninstall lock and a 24 h delay to disable.

App Android qui bloque le porno sur tout le téléphone :

- **Sites** : les sites porno sont bloqués dans toutes les applis (filtre réseau local + Cloudflare Famille). Dans Chrome et Samsung Internet, une page de blocage s'affiche.
- **Moteurs de recherche** : Google, YouTube (mode restreint strict), Bing et DuckDuckGo sont forcés en mode sûr. Une recherche porno efface le champ et affiche la page de blocage. Les mots courants qui ressemblent à un terme bloqué passent (Pornic, tee-shirt XXXL, « chien à poil long », Moby Dick, nue-propriété), et Focus attend que tu aies fini de taper : « analyse » ne bloque pas au moment où tu as écrit « anal ».
- **Images** : une IA tourne sur le téléphone (rien n'est envoyé en ligne) et floute la nudité, la lingerie et les maillots de bain féminins, dans toutes les applis. Chaque zone suspecte est revérifiée de plus près avant d'être floutée. Les flous restent en place quand un menu ou un dialogue s'ouvre par-dessus, et reviennent aussitôt quand tu rallumes l'écran, refermes le volet de notifications ou reviens dans l'appli.
- **Physiques masculins jamais floutés** : torse nu, abdos, slip de pose, short, maillot de bain d'homme. Un second modèle reconnaît homme ou femme sur le visage, car le premier prend souvent les hommes aux cheveux longs (David Laid, Zyzz...) pour des femmes. Sans visage de femme net, une « poitrine nue » n'est floutée que si l'IA voit un autre indice plus bas sur le même corps, car des pectoraux lisses y ressemblent beaucoup. Les tenues de sport (brassière, legging) ne sont pas floutées non plus.
- **Vidéos** (TikTok, Reels, Shorts) : dès qu'un maillot ou de la lingerie est vu dans une vidéo plein écran, **toute la vidéo** est floutée, pas seulement la zone repérée (le corps bouge, un petit flou laissait voir le reste). Vu deux fois sur la même vidéo, le flou reste jusqu'à la vidéo suivante, même quand l'IA ne voit plus rien pendant quelques secondes (dos tourné, mouvement) : il ne clignote plus. Il part quand tu fais défiler, ou quand l'IA ne voit plus rien pendant 4 s (et 4 analyses de suite). Pendant le défilement qui suit une vidéo floutée, l'écran reste flou le temps de vérifier la suivante (une fraction de seconde). L'écran noir avec retour à l'accueil n'arrive que pour une nudité sans ambiguïté (parties génitales), vue deux fois de suite. Une « poitrine nue » ou des « fesses nues » seules ne suffisent pas : pour l'IA, des pectoraux lisses ou une épaule de dos y ressemblent trop. Un physique mal lu est donc au pire flouté, jamais sorti de l'appli.
- **Défilement** (1.5, revu en 1.6) : dans une grille ou un fil (résultats de recherche TikTok, Instagram...), les flous **suivent leur image** quand tu fais défiler, au lieu de flouter tout l'écran. Sur une page qui a des images floutées, la bande qui vient d'entrer à l'écran est couverte d'un voile sombre jusqu'à son analyse ; en défilement rapide, le voile couvre donc toute la liste, mais pas l'en-tête de la page. Il se lève en fondu dès que la page ralentit et a été analysée (environ une seconde). Une page sans rien de flouté défile sans voile. Pendant que la page file, Focus ne capture et n'analyse rien : il attend qu'elle ralentisse. En quittant une appli floutée (accueil, applis récentes), les flous partent avec elle au lieu de rester posés sur l'écran d'accueil.
- **Flous plus calmes** (1.6) : un flou apparaît et s'efface en fondu, garde sa place et son texte d'une analyse à l'autre, et son image change en fondu. Sur une vidéo plein écran, le flou est deux fois plus fort (on ne devine plus la silhouette) et reste au moins 3 s après une détection, au lieu de clignoter. Les images d'une page ne sont redemandées à l'appli que quand elle défile ou change de page (au plus toutes les 5 s sinon).
- **Pages de maillots** (1.7) : quand la page parle de maillots de bain (recherche tapée « maillot de bain », « bikini », « lingerie »... ou mot-dièse #bikini), ou qu'elle montre déjà deux images floutées, un corps sans visage sûr y est jugé comme celui d'une femme et les seuils des maillots sont un peu plus bas : femme vue de dos, vignette coupée, haut de maillot seul. Mesuré sur 54 captures de la grille « maillot de bain » de TikTok : 114 vignettes floutées au lieu de 81, aucune des 15 captures de femmes habillées touchée. Une recherche qui parle d'hommes (« maillot de bain homme ») ne déclenche rien, et hors de ces pages les règles n'ont pas changé. Sur une page de maillots, environ 0,4 % des images de physiques masculins du banc seraient floutées (22 sur environ 6 000) : c'est le prix accepté, là seulement. Restent ratés : les très gros plans (une hanche, un bas de maillot seul), que l'IA ne voit pas du tout.
- **Vitesse** (1.7) : le flou arrive environ 0,5 s après la capture d'une page nouvelle (0,7 s avant) : l'IA passe sur 4 cœurs au lieu de 2 quand la page vient de changer, commence pendant que l'appli décrit ses images au lieu d'attendre, et n'est plus lancée avant l'arrêt du défilement (ces analyses-là étaient à refaire). Après un coup de pouce, le voile se lève 0,6 à 0,8 s après l'arrêt (1,2 à 1,8 s avant).
- **Plus légère et plus économe** (1.8) : le fichier à installer passe de 61 à 35 Mo. Le code jamais utilisé par Focus est retiré à la compilation, et la version 32 bits de l'IA (13 Mo, inutile sur les téléphones sortis depuis 2017 environ, dont le S23+) n'est plus incluse. L'IA ne recrée plus sa mémoire à chaque image analysée : elle relit et réécrit les mêmes zones d'un passage à l'autre, avec exactement les mêmes nombres (vérifié au bit près sur le PC), donc les mêmes flous. En mode économie d'énergie, ou quand le téléphone chauffe au point qu'Android commence à le ralentir, l'IA reste sur 2 cœurs au lieu de 4 pour les pages nouvelles : le flou arrive quelques centièmes de seconde plus tard, avec moins de chaleur et de batterie au moment où il en manque. Corrigé aussi : la page « Focus est verrouillé » affichait des caractères cassés (« dÃ©sactiver » au lieu de « désactiver »).
- **Pause** : après 3 images différentes floutées en 1 minute dans la même appli, pause et retour à l'accueil. Une même image qui défile à l'écran ne compte qu'une fois.
- **Contournements** : navigation privée bloquée ; autres navigateurs, VPN et Tor mis en pause.
- **Verrou fort** : désinstallation, mode sécurisé, réinitialisation, changement d'heure et autres VPN bloqués. Désactiver Focus demande **24 h d'attente**, puis une confirmation.
- **Aide** : compteur de jours, record, blocages de la semaine, bouton « J'ai envie » (2 min de respiration guidée et tes raisons).

---

## Installer Focus sur ton Samsung (une seule fois, environ 15 min)

### 1. Préparer le téléphone

1. **Options de développement** : Paramètres > À propos du téléphone > Informations sur le logiciel, puis touche 7 fois « Numéro de version ».
2. **Débogage USB** : Paramètres > Options de développement > Débogage USB > activer.
3. **Auto Blocker** (si présent) : Paramètres > Sécurité et confidentialité > Auto Blocker > désactiver.
4. **Retirer les comptes, temporairement** : Paramètres > Comptes et sauvegarde > Gérer les comptes, puis retire chaque compte (Google, Samsung, WhatsApp...).
   - Tes données ne sont pas effacées : tu remets les comptes 5 minutes plus tard.
   - Android exige ça pour activer le verrou fort. Le script te dit s'il en reste.
5. Si tu as un **Dossier sécurisé** ou **Dual Messenger**, supprime-les (le script te le dira aussi).

### 2. Lancer l'installation

1. Branche le téléphone au PC en USB et accepte « Autoriser le débogage USB » sur le téléphone.
2. Dans ce dossier, fais un clic droit sur `scripts\installer-focus.ps1` > **Exécuter avec PowerShell**.
   Ou dans un terminal :

   ```bash
   powershell -ExecutionPolicy Bypass -File scripts\installer-focus.ps1
   ```

3. Si Play Protect affiche un avertissement sur le téléphone, choisis « Installer quand même ».
   Focus utilise l'accessibilité, un VPN et l'administration de l'appareil : c'est ce qui le rend suspect aux yeux de Play Protect.

### 3. Finir

1. Remets tes comptes : Paramètres > Comptes et sauvegarde.
2. Dans Focus, suis les étapes : raisons, filtre réseau (accepte la « connexion VPN »), batterie.
3. Par sécurité : Paramètres > Batterie > Limites d'utilisation en arrière-plan > **Applications jamais en veille** > ajoute Focus.

---

## Au quotidien

| Tu veux... | Comment |
|---|---|
| Ajouter un site à bloquer | Réglages > Sites bloqués (immédiat) |
| Bloquer une appli entière | Réglages > Applications bloquées (immédiat) |
| Retirer un site ou débloquer une appli | Même endroit : la demande attend 24 h, puis tu la confirmes dans « Modifications en attente » |
| Désactiver Focus | Réglages > Désactiver la protection : 24 h d'attente, puis confirmation |
| Vérifier que tout marche | Touche le badge « Protection active » en haut de l'accueil (écran Diagnostic) |

## Sortie de secours (uniquement depuis le PC)

Si Focus pose un vrai problème (bug, téléphone qui rame...), branche le téléphone et lance `scripts\secours-retirer.ps1`.
Il désactive tout proprement, retire le verrou et désinstalle Focus, sans attendre 24 h. Il faut taper `OUI` pour confirmer.

## Mettre à jour Focus

1. `build.ps1` : compile une nouvelle version dans `Focus.apk`.
2. `scripts\mettre-a-jour.ps1` : installe la mise à jour en gardant le verrou fort, le compteur et les réglages.

> **Garde le dossier `keystore`** : c'est la signature de l'app. Sans lui, impossible de mettre Focus à jour sans le désinstaller.

---

## Limites à connaître

- **Une fraction de seconde peut passer.** Une image peut être visible environ 0,3 à 0,6 s : à l'ouverture d'une nouvelle page, ou quand une nouvelle image apparaît en faisant défiler.
- **Erreurs mesurées** sur le banc d'essai (photos réelles, résultats détaillés plus bas) :
  - **Physiques masculins et photos ordinaires** : aucune des 1 430 photos du banc n'est floutée à tort, que ce soit dans un fil type Instagram, en plein écran ou en grille. Parmi elles, 1 168 images tirées des vidéos de David Laid, Zyzz, Sam Sulek, Chris Bumstead et Jeff Seid.
  - **Marge de sécurité** : le banc refait aussi le test avec tous les seuils abaissés de 0,05 puis de 0,10. Aucune image de physique masculin n'est floutée, même à 0,10 de moins. Les 5 photos qui le seraient montrent des femmes habillées (débardeur, tenue de sport). Sur le téléphone, les images ne sont jamais exactement celles du banc : c'est cette marge qui évite les faux flous.
  - **Maillots de bain féminins** (114 photos) : 54 % sont floutés dans un fil, 55 % en grille, 51 % en plein écran, et 63 % dans au moins une de ces vues. Les compétitrices en bikini ressemblent trop, pour l'IA, à une femme en brassière de sport : entre les deux, Focus choisit de ne pas flouter les tenues de sport.
  - **Sur TikTok** (vrai téléphone, 19 nov. 2026, en faisant défiler) : 13 vidéos en maillot sur 15 floutées en entier, la plupart en moins d'une seconde. Aucune des 24 vidéos de physiques masculins regardées (Sam Sulek, CBum en slip de pose, Zyzz, hommes en short de bain et en slip de bain à la plage) n'a été floutée, ni les femmes habillées des vidéos « try on ». Rejoué sur le PC : 34 autres vidéos de physiques masculins (David Laid compris), aucune touchée. Restent ratées : une femme vue de dos en string, visage tourné (le genre du visage est incertain), et deux femmes en acrobaties tête en bas. Le début d'une nouvelle vidéo peut rester net une demi-seconde à une seconde.
  - **Nudité sans visage visible** : pour ne jamais flouter des pectoraux, une poitrine nue sans visage de femme net n'est floutée que si l'IA voit un autre indice plus bas sur le même corps (sexe, fesses, bas de maillot). Le score seul ne suffit pas : les pectoraux de David Laid sortent en « poitrine nue » à 0,90, autant qu'une vraie poitrine. Les sites porno, eux, restent bloqués par le filtre réseau.
  - **Nudité explicite** : le banc ne contient pas de photos de nudité, donc ces seuils-là (sexe, poitrine nue) sont réglés pour ne jamais toucher un physique masculin, sans mesure de ce qu'ils attrapent.
  - **Rien ne se défloute** : c'est voulu.
- **Wi-Fi qui bloque le DNS** (bureau, hôtel...) : Focus passe automatiquement par le DNS chiffré de Cloudflare Famille, avec le même filtrage.
- **Réinitialisation physique.** La réinitialisation est bloquée dans les réglages. Celle du mode Recovery (boutons du téléphone) reste possible, mais elle efface tout le téléphone.
- **Applis protégées.** Certaines applis interdisent les captures d'écran (banque, Netflix...) : Focus ne peut pas les analyser. Dans un navigateur, ce cas correspond à la navigation privée et il est bloqué.
- **Batterie.** L'analyse d'écran consomme de la batterie quand l'écran est allumé, surtout pendant les vidéos et le défilement (estimation avant optimisation : 10 à 20 % par jour ; pas encore mesuré sur un vrai téléphone). Écran éteint, Focus ne fait rien. Un écran qui ne change pas n'est pas réanalysé, et quand une partie seulement de l'écran change (vidéo en haut, commentaires dessous), l'IA ne recalcule que cette partie. L'écran Diagnostic affiche la part de calculs ainsi évités.
- **Téléphones 64 bits seulement** (depuis la 1.8) : tous les téléphones sortis depuis 2017 environ. Un vieux téléphone 32 bits refuserait l'installation.
- **Android 11 à 13.** Sur ces versions, Focus ne peut capturer que l'écran entier, flous compris : un flou reste en place jusqu'à ce que la page bouge, et la navigation privée de Samsung Internet n'est pas détectée. Ce fonctionnement n'a pas pu être essayé sur l'émulateur du PC (Android 15). Android 14 et plus n'ont pas ces limites.
- **DNS.** Les adresses des sites visités sont résolues par Cloudflare Famille (1.1.1.3). Aucune image ni aucun contenu de page n'est envoyé.
- **Les deux IA ne sont pas incluses dans ce dépôt** (licences différentes de celle du code). Télécharge-les et place-les dans `app/src/main/assets/` avant de compiler :
  - `nudenet_320n.onnx` : modèle 320n de [NudeNet](https://github.com/notAI-tech/NudeNet) (AGPL-3.0) ;
  - `genderage.onnx` : modèle genderage d'[InsightFace](https://github.com/deepinsight/insightface) (usage non commercial uniquement).

---

## Pour les développeurs

- `core/` : logique pure, testée sur PC (`gradle :core:test`) : DNS, paquets IP, filtres de domaines et de mots-clés, décodage de l'IA, règles de décision, plus un test qui charge le vrai modèle.
  - `ScreenAnalyzer.kt` + `Nsfw.kt` : exactement le même code d'analyse que sur le téléphone (zones analysées, double vérification, genre de la personne, seuils).
  - `PixelMemo.kt` : mémoire des zones d'écran déjà analysées (pas de recalcul quand les pixels n'ont pas changé). `SeenImages.kt` : reconnaît une image déjà comptée, même après un défilement. `ScrollTrack.kt` : suit le défilement annoncé par l'appli, pour que les flous restent sur leur image. `SoftBlur.kt` : le flou des calques, calculé une fois sur une petite image. `MovedMemo.kt` : reprend le résultat d'une vignette déjà analysée qui a seulement changé de place. `SwimwearWords.kt` : mots et mots-dièse qui font d'une page une « page de maillots » (règles : `NsfwRules.swimwearPage`).
  - Banc d'essai sur photos réelles :

    ```bash
    gradle :core:test --tests "*CalibrationTest*" --rerun -Dfocus.calib=C:\Users\<toi>\Android\dl\calib_ov
    ```

    Rapport dans `core/build/calibration/rapport.txt`, images en erreur dans `a_revoir/`.
    - Le premier passage prend une dizaine de minutes. Les résultats bruts de l'IA sont ensuite gardés dans `core/build/banc-memoire/` : les passages suivants (autres seuils, autres règles) prennent quelques secondes.
    - La partie « Marges » du rapport refait le test avec tous les seuils abaissés de 0,05 et de 0,10. Une photo « non » qui y apparaît passe de justesse aujourd'hui. **Avant de livrer un changement de règles : 0 photo « non » floutée, et aucune image de physique masculin dans les marges.**
  - Comparer plusieurs réglages de seuils d'un coup (ils se changent dans `RulesLabTest.kt`), résultat dans `core/build/calibration/comparaison.txt` :

    ```bash
    gradle :core:test --tests "*RulesLabTest*" --rerun -Dfocus.calib=C:\Users\<toi>\Android\dl\calib_ov -Dfocus.lab=true
    ```

  - Vérifier qu'une même photo qui défile garde la même empreinte (règle « 3 images différentes en 1 minute »), résultat dans `core/build/calibration/empreintes.txt` :

    ```bash
    gradle :core:test --tests "*SeenImagesBenchTest*" --rerun -Dfocus.calib=C:\Users\<toi>\Android\dl\calib_ov
    ```
  - Rejouer une vraie capture d'écran du téléphone, zone par zone (détections, vérification, flous). `focus.nodes` liste les images de l'écran (gauche,haut,droite,bas) :

    ```bash
    gradle :core:test --tests "*DebugDetectionsTest.screen*" --rerun -Dfocus.screen=capture.png "-Dfocus.nodes=64,683,529,1148;551,683,1016,1148"
    ```

  - Rejouer sur le PC ce que le téléphone a vraiment vu (diagnostic, depuis le PC uniquement) :
    1. `adb shell setprop log.tag.FocusDiag DEBUG` : chaque analyse est détaillée dans `adb logcat -s FocusDiag` et sa capture gardée dans `Android/data/com.focus.guard/files/diag` (images de l'écran, détections brutes de chaque zone, flous).
    2. `adb pull /sdcard/Android/data/com.focus.guard/files/diag <dossier>`, puis un fichier `etiquettes.txt` dans ce dossier (`00:34:36-00:35:58 oui`, `oui` / `non` / `grille` / `ignore`) et éventuellement `evenements.txt` (heures des défilements, pour le résultat vidéo par vidéo).
    3. `gradle :core:test --tests "*ReplayTest*" --rerun -Dfocus.replay=<dossier>` : rapport dans `core/build/calibration/rejeu.txt` ; `-Dfocus.explain=<capture1>;<capture2>` détaille une capture zone par zone.
    4. Éteindre : `adb shell setprop log.tag.FocusDiag INFO` (ou redémarrer le téléphone). Au démarrage suivant de Focus, les captures sont effacées. Il ne s'allume jamais depuis le téléphone, et s'arrête de garder des captures après 1 500.

  - Répartition des avis du modèle homme / femme par groupe de photos (pour régler ses seuils) :

    ```bash
    gradle :core:test --tests "*FaceGenderStatsTest*" --rerun -Dfocus.facestats=C:\Users\<toi>\Android\dl\calib_ov
    ```
  - Test du DNS contre le vrai Cloudflare Famille :

    ```bash
    gradle :core:test --tests "*LiveDnsTest*" --rerun -Dfocus.live=true
    ```
- `app/` : l'app Android (Kotlin, Jetpack Compose).
  - Version release réduite par R8 (`app/proguard-rules.pro`) : le code inutilisé est retiré, sans optimisation ni changement de noms. Optimisé, R8 faussait la mesure d'un texte de l'interface (« jour / s » sous le compteur, vu sur l'émulateur). Dans un plantage, les fichiers s'appellent « SourceFile », mais classes, fonctions et numéros de ligne sont les vrais. Ne pas retirer les règles d'ONNX Runtime : son code natif retrouve ses classes Java par leur nom. Version non réduite, pour comparer : `gradle assembleRelease -PnoShrink`.
  - `vpn/FocusVpnService.kt` : filtre réseau local.
  - `screen/ScreenGuardService.kt` : lecture d'écran, analyse et floutage.
  - `screen/NsfwDetector.kt` : IA ONNX.
  - `screen/OverlayManager.kt` : flous et page de blocage.
  - `admin/Lockdown.kt` : verrou fort.
  - `admin/Guardian.kt` : surveillance.
  - `ui/` : les écrans.
- Outils installés dans `%USERPROFILE%\Android` : JDK 17, SDK Android, Gradle 8.10.2.
- `gradlew.bat` (à la racine) lance Gradle 8.10.2 sans rien régler sur le PC : sans JAVA_HOME, il prend le JDK 17 de `%USERPROFILE%\Android`. Exemple : `gradlew.bat assembleRelease`. `build.ps1` reste la façon de produire `Focus.apk`.
