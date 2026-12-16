# Allège Discord sans toucher à son code (interdit par les CGU, et écrasé à chaque mise à jour) :
# ferme Discord, vide les caches / logs / crash dumps, supprime les anciennes versions,
# coupe le lancement au démarrage de Windows, puis relance Discord.
#   .\optimiser-discord.ps1                   -> demande confirmation avant de fermer Discord
#   .\optimiser-discord.ps1 -Oui              -> sans confirmation
#   .\optimiser-discord.ps1 -GarderDemarrage  -> laisse Discord se lancer avec Windows
param([switch]$Oui, [switch]$GarderDemarrage)

$roaming = Join-Path $env:APPDATA 'discord'
$local   = Join-Path $env:LOCALAPPDATA 'Discord'
$runKey  = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run'

if (-not (Test-Path (Join-Path $local 'Update.exe'))) {
    Write-Host "Discord introuvable dans $local" -ForegroundColor Red
    exit 1
}

function Get-TailleMo([string[]]$chemins) {
    $total = 0
    foreach ($c in $chemins) {
        if (Test-Path $c) { $total += (Get-ChildItem $c -Recurse -File -Force -ErrorAction SilentlyContinue | Measure-Object Length -Sum).Sum }
    }
    [math]::Round($total / 1MB)
}

# 1. Fermer Discord : il garde ses caches ouverts tant qu'il tourne
if (Get-Process Discord -ErrorAction SilentlyContinue) {
    if (-not $Oui) {
        Write-Host "Discord va se fermer (tu seras déconnecté du vocal pendant ~1 min)." -ForegroundColor Yellow
        Read-Host "Entrée pour continuer, Ctrl+C pour annuler" | Out-Null
    }
    Get-Process Discord -ErrorAction SilentlyContinue | Stop-Process -Force
    $limite = (Get-Date).AddSeconds(15)
    while ((Get-Process Discord -ErrorAction SilentlyContinue) -and (Get-Date) -lt $limite) { Start-Sleep -Milliseconds 300 }
}

# 2. Caches, logs et crash dumps : Discord les recrée tout seul. On ne touche PAS à
#    Local Storage / IndexedDB / Session Storage (ta connexion et tes réglages locaux).
$aVider = 'Cache', 'Code Cache', 'GPUCache', 'DawnGraphiteCache', 'DawnWebGPUCache', 'Shared Dictionary',
          'Crashpad', 'sentry', 'logs', 'module_data\crashlogs' | ForEach-Object { Join-Path $roaming $_ }

# Anciennes versions laissées par les mises à jour (on garde la plus récente)
$anciennes = Get-ChildItem $local -Directory -Filter 'app-*' |
    Sort-Object { [version]($_.Name -replace '^app-', '') } -Descending |
    Select-Object -Skip 1 | ForEach-Object { $_.FullName }

$avant = Get-TailleMo ($aVider + $anciennes)
foreach ($c in $aVider) {
    if (Test-Path $c) { Get-ChildItem $c -Force | Remove-Item -Recurse -Force -ErrorAction SilentlyContinue }
}
foreach ($c in $anciennes) { Remove-Item $c -Recurse -Force -ErrorAction SilentlyContinue }
$libere = $avant - (Get-TailleMo ($aVider + $anciennes))
Write-Host "Nettoyé : $libere Mo libérés sur le disque" -ForegroundColor Green

# 3. Lancement avec Windows : on retire l'entrée, exactement comme le bouton "Ouvrir Discord"
#    dans Paramètres > Paramètres Windows (c'est là qu'on la remet si besoin).
if (-not $GarderDemarrage -and (Get-ItemProperty $runKey -Name Discord -ErrorAction SilentlyContinue)) {
    Remove-ItemProperty $runKey -Name Discord
    Write-Host "Discord ne se lance plus au démarrage de Windows" -ForegroundColor Green
}

# 4. Relancer Discord
Start-Process (Join-Path $local 'Update.exe') -ArgumentList '--processStart', 'Discord.exe'
Write-Host "Discord relancé."
