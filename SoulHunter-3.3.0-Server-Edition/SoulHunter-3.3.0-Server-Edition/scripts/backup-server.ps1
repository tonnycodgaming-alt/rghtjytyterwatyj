param(
    [Parameter(Mandatory=$true)][string]$ServerRoot,
    [string]$BackupDirectory = (Join-Path $PSScriptRoot '..\backups')
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path -LiteralPath $ServerRoot).Path
$serverJar = Get-ChildItem -LiteralPath $root -Filter 'paper*.jar' -File | Select-Object -First 1
if (-not $serverJar) {
    Write-Error "No paper*.jar found in $root. Set -ServerRoot to the server folder."
}
$java = Get-CimInstance Win32_Process -Filter "name = 'java.exe'" | Where-Object { $_.CommandLine -like "*$($serverJar.Name)*" }
if ($java) {
    Write-Error 'The server appears to be running. Stop it cleanly before backing up worlds and SQLite.'
}
New-Item -ItemType Directory -Force -Path $BackupDirectory | Out-Null
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
$destination = Join-Path (Resolve-Path $BackupDirectory).Path "SoulHunter-server-$stamp.zip"
$items = @(Get-ChildItem -LiteralPath $root -Directory | Where-Object { Test-Path -LiteralPath (Join-Path $_.FullName 'level.dat') } | ForEach-Object { $_.FullName })
$soulHunterData = Join-Path $root 'plugins\SoulHunter'
if (Test-Path -LiteralPath $soulHunterData) { $items += $soulHunterData } else { Write-Warning 'No plugins/SoulHunter data folder found; database/config will not be included.' }
if (-not $items) { throw 'No world folders or SoulHunter data folder were found.' }
Compress-Archive -LiteralPath $items -DestinationPath $destination -CompressionLevel Optimal
Write-Host "Backup created: $destination" -ForegroundColor Green
