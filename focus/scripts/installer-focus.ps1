# Installe Focus sur le téléphone branché en USB et active le verrou fort.
# A lancer UNE fois, téléphone branché, débogage USB activé, comptes retirés (le script vérifie tout).
param([string]$Apk = (Join-Path (Split-Path $PSScriptRoot -Parent) 'Focus.apk'))

$ErrorActionPreference = 'Continue'
# Garde la fenetre ouverte quand le script est lance par double-clic / "Executer avec PowerShell".
function Pause-IfInteractive { if ([Environment]::UserInteractive -and -not [Console]::IsInputRedirected) { Write-Host ""; Read-Host "Appuie sur Entree pour fermer" | Out-Null } }
$pkg = 'com.focus.guard'
$admin = "$pkg/.admin.AdminReceiver"
$a11y = "$pkg/$pkg.screen.ScreenGuardService"
$adb = Join-Path $env:USERPROFILE 'Android\sdk\platform-tools\adb.exe'

function Step([string]$t) { Write-Host ""; Write-Host "== $t" -ForegroundColor Cyan }
function Ok([string]$t) { Write-Host "   $t" -ForegroundColor Green }
function Fail([string]$t, [int]$code = 1) { Write-Host ""; Write-Host $t -ForegroundColor Red; Pause-IfInteractive; exit $code }
function Adb { & $adb @args 2>&1 | ForEach-Object { "$_" } }

if (-not (Test-Path $adb)) { Fail "adb introuvable ($adb)." }
if (-not (Test-Path $Apk)) { Fail "Focus.apk introuvable ($Apk). Lance d'abord build.ps1." }

Step "1/7 Téléphone"
& $adb start-server 2>&1 | Out-Null
$list = Adb devices
if ($list | Select-String "unauthorized") { Fail "Sur le téléphone, accepte « Autoriser le débogage USB », puis relance ce script." }
$devices = @($list | Select-String "\tdevice$")
if ($devices.Count -eq 0) { Fail "Aucun téléphone détecté. Branche-le en USB et active le débogage USB (voir LISEZ-MOI.md)." }
if ($devices.Count -gt 1) { Fail "Plusieurs appareils sont branchés : n'en garde qu'un." }
$model = (Adb shell getprop ro.product.model) -join ''
$release = (Adb shell getprop ro.build.version.release) -join ''
$sdk = [int]((Adb shell getprop ro.build.version.sdk) -join '')
Ok "$model (Android $release)"
if ($sdk -lt 30) { Fail "Focus demande Android 11 minimum." }

Step "2/7 Installation de Focus"
$out = Adb install -r -t "$Apk"
if (-not ($out -match 'Success')) {
    $out | Write-Host
    Fail "Installation refusée. Si une fenêtre Play Protect s'affiche sur le téléphone, choisis « Installer quand même ». Si « Auto Blocker » est activé (Paramètres > Sécurité et confidentialité), désactive-le puis relance."
}
Ok "Focus installé"

Step "3/7 Verrou"
$dp = (Adb shell dumpsys device_policy) -join "`n"
if ($dp -match "(?s)Device Owner.{0,400}?package=$([regex]::Escape($pkg))") {
    Ok "Verrou fort déjà actif"
} else {
    # Le verrou fort demande un téléphone sans compte ni autre espace. Sinon : verrou moyen (administrateur +
    # pages de contournement refermées par la lecture d'écran), sans rien supprimer.
    $why = @()
    $users = @(Adb shell pm list users | Select-String "UserInfo\{")
    if ($users.Count -gt 1) { $why += "un autre espace (Dossier sécurisé, Dual Messenger ou profil pro)" }
    $acc = Adb shell dumpsys account
    $types = @($acc | Select-String "Account \{name=.*, type=([^\}]+)\}" | ForEach-Object { $_.Matches[0].Groups[1].Value } | Sort-Object -Unique)
    if ($types.Count -gt 0) { $why += "$($types.Count) type(s) de comptes" }
    $strong = $false
    if ($why.Count -eq 0) {
        $r = (Adb shell dpm set-device-owner $admin) -join "`n"
        if ($r -match 'Success') { Ok "Verrou fort activé"; $strong = $true } else { Write-Host "   $r"; $why += "refus d'Android" }
    }
    if (-not $strong) {
        Write-Host "   Verrou fort impossible : $($why -join ', ')." -ForegroundColor Yellow
        Write-Host "   (Pour l'avoir : retire comptes et espaces, puis relance ce script.)" -ForegroundColor Yellow
        $r = (Adb shell dpm set-active-admin --user 0 $admin) -join "`n"
        if ($r -match 'Success|already') { Ok "Verrou moyen activé (Focus ne peut plus être désinstallé sans passer par lui)" }
        else { Write-Host "   $r"; Fail "Activation de l'administrateur refusée." }
    }
}

Step "4/7 Permission de surveillance"
Adb shell pm grant $pkg android.permission.WRITE_SECURE_SETTINGS | Out-Null
Ok "Focus pourra réactiver sa lecture d'écran si on la coupe"

Step "5/7 Lecture de l'écran"
# Android 13 et plus : une appli installée hors Play Store est en « paramètres restreints » et ne peut pas
# activer l'accessibilité. Cette autorisation la lève (sans effet sur les anciens Android).
Adb shell appops set $pkg ACCESS_RESTRICTED_SETTINGS allow | Out-Null
$cur = ((Adb shell settings get secure enabled_accessibility_services) -join '').Trim()
if (-not $cur -or $cur -eq 'null') { $new = $a11y }
elseif ($cur -like "*$pkg/*") { $new = $cur }
else { $new = $cur + ':' + $a11y }
Adb shell settings put secure enabled_accessibility_services "$new" | Out-Null
Adb shell settings put secure accessibility_enabled 1 | Out-Null
Ok "Activée"

Step "6/7 Batterie"
Adb shell dumpsys deviceidle whitelist "+$pkg" | Out-Null
Ok "Focus ne sera pas mis en veille"

Step "7/7 Lancement"
Adb shell am start -n "$pkg/.ui.MainActivity" | Out-Null
Ok "Focus est ouvert sur le téléphone"

Write-Host ""
Write-Host "C'est fini." -ForegroundColor Green
Write-Host "1. Remets tes comptes (Google, Samsung...) dans Paramètres > Comptes et sauvegarde."
Write-Host "2. Termine les étapes affichées dans Focus sur le téléphone."
Write-Host "3. Garde ce dossier : il contient la sortie de secours (scripts\secours-retirer.ps1)."
Pause-IfInteractive
