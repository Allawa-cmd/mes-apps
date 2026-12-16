# Compile Focus : lance les tests puis produit Focus.apk a la racine du projet.
# Usage : clic droit > Executer avec PowerShell, ou dans un terminal : .\build.ps1
$ErrorActionPreference = 'Continue'
$root = $PSScriptRoot
$tools = Join-Path $env:USERPROFILE 'Android'
$env:JAVA_HOME = Join-Path $tools 'jdk-17'
$env:ANDROID_HOME = Join-Path $tools 'sdk'
$gradle = Join-Path $tools 'gradle-8.10.2\bin\gradle.bat'
foreach ($p in @("$env:JAVA_HOME\bin\java.exe", $gradle, $env:ANDROID_HOME)) {
    if (-not (Test-Path $p)) { Write-Host "Outil manquant : $p" -ForegroundColor Red; exit 1 }
}

# Cle de signature locale. A GARDER : sans elle, impossible de mettre a jour Focus sans le desinstaller.
$ks = Join-Path $root 'keystore'
if (-not (Test-Path "$ks\keystore.properties")) {
    New-Item -ItemType Directory -Force $ks | Out-Null
    $pass = [guid]::NewGuid().ToString('N')
    & "$env:JAVA_HOME\bin\keytool.exe" -genkeypair -keystore "$ks\focus.jks" -storepass $pass -keypass $pass `
        -alias focus -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Focus" 2>&1 | Out-Null
    if ($LASTEXITCODE -ne 0) { Write-Host "Creation de la cle impossible" -ForegroundColor Red; exit 1 }
    @("storeFile=keystore/focus.jks", "storePassword=$pass", "keyAlias=focus", "keyPassword=$pass") |
        Set-Content -Encoding ASCII "$ks\keystore.properties"
    Write-Host "Cle de signature creee dans $ks"
}

Push-Location $root
& $gradle --console=plain :core:test :app:assembleRelease
$code = $LASTEXITCODE
Pop-Location
if ($code -ne 0) { Write-Host "La compilation a echoue." -ForegroundColor Red; exit $code }

Copy-Item "$root\app\build\outputs\apk\release\app-release.apk" "$root\Focus.apk" -Force
$size = (Get-Item "$root\Focus.apk").Length / 1MB
Write-Host ("OK : {0} ({1:N1} Mo)" -f "$root\Focus.apk", $size) -ForegroundColor Green
