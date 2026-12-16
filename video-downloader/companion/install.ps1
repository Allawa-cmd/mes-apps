# Installe le compagnon yt-dlp de l'extension Video Downloader pour Chrome, Edge, Brave et Chromium.
$ErrorActionPreference = 'Stop'
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$extensionId = 'cgcpblgccffemfkllmfmekajmdcoanmh'
$hostName = 'com.videodownloader.companion'

function Find-Tool($name) {
  $cmd = Get-Command $name -ErrorAction SilentlyContinue | Select-Object -First 1
  if ($cmd) { return $cmd.Source }
  return $null
}

$node = Find-Tool 'node'
if (-not $node) {
  Write-Host "Node.js est introuvable. Installez-le avec :  winget install OpenJS.NodeJS.LTS" -ForegroundColor Red
  exit 1
}
$ytdlp = Find-Tool 'yt-dlp'
if (-not $ytdlp) {
  Write-Host "yt-dlp est introuvable. Installez-le avec :  winget install yt-dlp.yt-dlp" -ForegroundColor Red
  Write-Host "(cela installe aussi ffmpeg), puis relancez ce script."
  exit 1
}
$ffmpeg = Find-Tool 'ffmpeg'
if (-not $ffmpeg) {
  Write-Host "Attention : ffmpeg introuvable, la fusion audio + vidéo de yt-dlp ne marchera pas." -ForegroundColor Yellow
}

$downloads = (New-Object -ComObject Shell.Application).NameSpace('shell:Downloads').Self.Path
if (-not $downloads) { $downloads = Join-Path $env:USERPROFILE 'Downloads' }

$utf8 = New-Object System.Text.UTF8Encoding $false

$config = [ordered]@{ ytdlp = $ytdlp; ffmpeg = $ffmpeg; node = $node; outDir = $downloads }
[IO.File]::WriteAllText((Join-Path $here 'config.json'), ($config | ConvertTo-Json), $utf8)

$bat = Join-Path $here 'host.bat'
[IO.File]::WriteAllText($bat, "@echo off`r`n`"$node`" `"%~dp0host.js`" %*`r`n", [System.Text.Encoding]::Default)

$manifestPath = Join-Path $here "$hostName.json"
$manifest = [ordered]@{
  name            = $hostName
  description     = 'Compagnon yt-dlp de Video Downloader'
  path            = $bat
  type            = 'stdio'
  allowed_origins = @("chrome-extension://$extensionId/")
}
[IO.File]::WriteAllText($manifestPath, ($manifest | ConvertTo-Json), $utf8)

$browsers = [ordered]@{
  'Google Chrome'  = 'HKCU:\Software\Google\Chrome\NativeMessagingHosts'
  'Microsoft Edge' = 'HKCU:\Software\Microsoft\Edge\NativeMessagingHosts'
  'Brave'          = 'HKCU:\Software\BraveSoftware\Brave-Browser\NativeMessagingHosts'
  'Chromium'       = 'HKCU:\Software\Chromium\NativeMessagingHosts'
}
foreach ($b in $browsers.GetEnumerator()) {
  New-Item -Path "$($b.Value)\$hostName" -Value $manifestPath -Force | Out-Null
}

Write-Host ""
Write-Host "Compagnon installé." -ForegroundColor Green
Write-Host "  yt-dlp  : $ytdlp"
Write-Host "  ffmpeg  : $ffmpeg"
Write-Host "  Dossier : $downloads"
Write-Host ""
Write-Host "Rechargez l'extension (ou redémarrez le navigateur) pour qu'elle le détecte."
