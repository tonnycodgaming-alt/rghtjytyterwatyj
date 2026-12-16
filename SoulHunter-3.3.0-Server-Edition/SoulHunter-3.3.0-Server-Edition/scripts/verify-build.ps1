param([string]$Jar = 'Paper-Plugin\target\SoulHunter-3.3.0.jar')
$ErrorActionPreference = 'Stop'
if (-not (Test-Path -LiteralPath $Jar)) { throw "Build artifact not found: $Jar. Run the GitHub Actions build first." }
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::OpenRead((Resolve-Path $Jar).Path)
try {
    $plugin = $zip.GetEntry('plugin.yml')
    if (-not $plugin) { throw 'JAR is missing plugin.yml.' }
    $reader = [System.IO.StreamReader]::new($plugin.Open())
    try { $yaml = $reader.ReadToEnd() } finally { $reader.Dispose() }
    if ($yaml -notmatch '(?m)^name:\s*SoulHunter\s*$') { throw 'plugin.yml does not identify SoulHunter.' }
    if ($yaml -notmatch '(?m)^version:\s*3\.3\.0\s*$') { throw 'JAR version is not 3.3.0.' }
    Write-Host "JAR structure looks valid: $Jar" -ForegroundColor Green
    Write-Host 'This checks archive metadata only; it does not prove runtime compatibility.' -ForegroundColor Yellow
} finally { $zip.Dispose() }
