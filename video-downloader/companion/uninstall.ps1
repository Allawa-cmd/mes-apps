# Désinstalle le compagnon yt-dlp (clés de registre et fichiers générés).
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$hostName = 'com.videodownloader.companion'

foreach ($base in @(
    'HKCU:\Software\Google\Chrome\NativeMessagingHosts',
    'HKCU:\Software\Microsoft\Edge\NativeMessagingHosts',
    'HKCU:\Software\BraveSoftware\Brave-Browser\NativeMessagingHosts',
    'HKCU:\Software\Chromium\NativeMessagingHosts')) {
  Remove-Item -Path "$base\$hostName" -Force -ErrorAction SilentlyContinue
}
foreach ($f in @('config.json', 'host.bat', "$hostName.json", 'host.log')) {
  Remove-Item -Path (Join-Path $here $f) -Force -ErrorAction SilentlyContinue
}
Write-Host "Compagnon désinstallé." -ForegroundColor Green
