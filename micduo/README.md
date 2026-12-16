# MicDuo

> Mix your mic with the sound of one specific app (e.g. your friend's voice chat) into a single virtual mic for Discord. Rust, Windows per-process audio capture.

Ton micro + le son de l'appli vocale où est ton pote → **un seul micro pour Discord**.
Les gens sur Discord vous entendent tous les deux.

```
 Ton micro ─────────┐
                    ├─► MicDuo (mélange) ─► CABLE Input ══► CABLE Output ─► Discord (micro)
 Appli du pote ─────┘
 (son capté directement dans l'appli, sans les autres sons du PC)
```

## Ce qu'il faut

- Windows 10 (version 2004 ou plus récente) ou Windows 11
- **VB-Audio Virtual Cable**

## Utilisation

1. Lance l'appli vocale de ton pote et appelle-le (pour qu'elle joue du son).
2. Ouvre **MicDuo.exe**.
3. **Ton micro** : laisse « Micro par défaut de Windows » ou choisis ton micro.
4. **L'appli vocale de ton pote** : choisis son `.exe` dans la liste
   (celles marquées « joue du son » font du son en ce moment ; clique *Actualiser* si elle n'y est pas).
5. **Envoyer le mélange vers** : `CABLE Input (VB-Audio Virtual Cable)` (choisi tout seul).
6. Clique **Démarrer**. Les barres vertes bougent quand toi ou ton pote parlez.
7. Dans **Discord** : Paramètres → Voix et vidéo → Périphérique d'entrée =
   **CABLE Output (VB-Audio Virtual Cable)**.

Les réglages sont gardés dans `micduo.json`, à côté de l'exe.
Si l'appli de ton pote est fermée puis relancée, MicDuo la retrouve tout seul.

## Bon à savoir

- **Prends un casque**, pas des haut-parleurs : sinon ton micro reprend la voix de ton pote et elle passe deux fois.
- Tu continues d'entendre ton pote normalement dans ton casque, rien ne change de ce côté.
- Si la voix de ton pote est coupée par moments dans Discord : dans Voix et vidéo, désactive
  « Déterminer automatiquement la sensibilité d'entrée » et baisse le seuil, ou coupe la réduction de bruit.
- MicDuo capte **tout** le son de l'appli choisie. Si c'est un navigateur (voc sur un site web),
  les autres onglets qui font du son passeront aussi.
- Dans ce sens-là seulement : ton pote n'entend pas les gens de Discord.

## Recompiler

```powershell
cargo build --release
```

L'exe sort dans `target\release\micduo.exe`.
Test de bout en bout (joue un bip 440 Hz dans « Dummy Output (Voicemod) » et vérifie qu'il arrive dans CABLE Output) :

```powershell
cargo build --release --examples; .\target\release\examples\selftest.exe "dummy output" 10
```
