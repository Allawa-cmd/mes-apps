# Focus : regles de R8 pour la version release (build.ps1).
# R8 retire le code jamais appele (surtout dans les bibliotheques de l'interface), sans reecrire le reste.

# Pas d'optimisation : le code garde est exactement celui d'avant. Essaye sur l'emulateur (21 nov. 2026) :
# optimise, R8 faisait passer le "s" de "jours" a la ligne sous le compteur de l'accueil (mesure du texte de
# l'interface faussee). Le gain de taille vient de toute facon du code retire.
-dontoptimize

# Noms gardes : le journal (adb logcat -s FocusScreen, FocusDiag...), l'ecran Diagnostic ("Derniere erreur notee",
# qui cherche le premier endroit de Focus dans l'erreur) et les rapports d'arret restent lisibles. Le code est
# quand meme retire et optimise.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable

# ONNX Runtime (les deux IA) : son code natif retrouve ses classes et ses methodes Java par leur nom (JNI), et sa
# bibliotheque ne fournit aucune regle pour R8. Sans ces lignes, l'IA ne se chargerait plus.
-keep class ai.onnxruntime.** { *; }
-keepclassmembers class ai.onnxruntime.** { native <methods>; }
-dontwarn ai.onnxruntime.**
