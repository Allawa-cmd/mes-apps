# Installe une nouvelle version de Focus (après build.ps1) sans perdre le verrou fort, le compteur ni les réglages.
param([string]$Apk = (Join-Path (Split-Path $PSScriptRoot -Parent) 'Focus.apk'))
$ErrorActionPreference = 'Continue'
# Garde la fenetre ouverte quand le script est lance par double-clic / "Executer avec PowerShell".
function Pause-IfInteractive { if ([Environment]::UserInteractive -and -not [Console]::IsInputRedirected) { Write-Host ""; Read-Host "Appuie sur Entree pour fermer" | Out-Null } }
$pkg = 'com.focus.guard'
$adb = Join-Path $env:USERPROFILE 'Android\sdk\platform-tools\adb.exe'
function Adb { & $adb @args 2>&1 | ForEach-Object { "$_" } }

if (-not (Test-Path $Apk)) { Write-Host "Focus.apk introuvable : lance d'abord build.ps1." -ForegroundColor Red; Pause-IfInteractive; exit 1 }
& $adb start-server 2>&1 | Out-Null
$devices = @(Adb devices | Select-String "\tdevice$")
if ($devices.Count -ne 1) { Write-Host "Branche un seul téléphone (débogage USB activé), puis relance." -ForegroundColor Red; Pause-IfInteractive; exit 1 }

$r = Adb install -r -t "$Apk"
$r | Write-Host
if (-not ($r -match 'Success')) { Write-Host "Mise à jour refusée." -ForegroundColor Red; Pause-IfInteractive; exit 1 }
Adb shell pm grant $pkg android.permission.WRITE_SECURE_SETTINGS | Out-Null
Adb shell appops set $pkg ACCESS_RESTRICTED_SETTINGS allow | Out-Null
Adb shell am start -n "$pkg/.ui.MainActivity" | Out-Null
Write-Host "Focus est à jour." -ForegroundColor Green
Pause-IfInteractive
