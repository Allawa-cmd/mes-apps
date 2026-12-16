# SORTIE DE SECOURS : retire Focus immédiatement du téléphone branché en USB.
# A n'utiliser que si Focus pose un vrai problème (bug, téléphone qui rame...).
$ErrorActionPreference = 'Continue'
# Garde la fenetre ouverte quand le script est lance par double-clic / "Executer avec PowerShell".
function Pause-IfInteractive { if ([Environment]::UserInteractive -and -not [Console]::IsInputRedirected) { Write-Host ""; Read-Host "Appuie sur Entree pour fermer" | Out-Null } }
$pkg = 'com.focus.guard'
$adb = Join-Path $env:USERPROFILE 'Android\sdk\platform-tools\adb.exe'
function Adb { & $adb @args 2>&1 | ForEach-Object { "$_" } }

Write-Host ""
Write-Host "SORTIE DE SECOURS" -ForegroundColor Yellow
Write-Host "Focus va être désactivé et désinstallé tout de suite, sans les 24 h d'attente."
Write-Host "Si c'est une envie, ferme cette fenêtre et ouvre plutôt « J'ai envie » dans Focus."
Write-Host ""
$c = Read-Host "Tape OUI (en majuscules) pour continuer"
if ($c -cne 'OUI') { Write-Host "Annulé. Focus reste actif." -ForegroundColor Green; Pause-IfInteractive; exit 0 }

& $adb start-server 2>&1 | Out-Null
$devices = @(Adb devices | Select-String "\tdevice$")
if ($devices.Count -ne 1) { Write-Host "Branche un seul téléphone (débogage USB activé), puis relance." -ForegroundColor Red; Pause-IfInteractive; exit 1 }

Write-Host "1/3 Désactivation propre (applis relâchées, restrictions retirées)..."
Adb shell am broadcast -n "$pkg/.admin.EmergencyReceiver" | Write-Host
Start-Sleep -Seconds 3

Write-Host "2/3 Retrait du verrou fort (si encore actif)..."
$policy = Adb shell dumpsys device_policy
if ($policy -match [regex]::Escape("ComponentInfo{$pkg/")) {
    Adb shell dpm remove-active-admin "$pkg/.admin.AdminReceiver" | Write-Host
} else {
    Write-Host "   Déjà retiré à l'étape 1."
}

Write-Host "3/3 Désinstallation..."
$r = Adb uninstall $pkg
$r | Write-Host
if ($r -match 'Success') { Write-Host "Focus a été retiré." -ForegroundColor Green }
else { Write-Host "La désinstallation a échoué : relance ce script dans quelques secondes." -ForegroundColor Red }
Pause-IfInteractive
