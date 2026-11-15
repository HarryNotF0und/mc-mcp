# Builds dist\mc-mcp-dsh-windows-<version>.zip: the DeepSeek Harness plugin, the bridge, the mod,
# Fabric API and the installer. Run from anywhere: powershell -File packaging\build-dsh-zip.ps1
param([switch]$SkipBuild)
$ErrorActionPreference = 'Stop'
$repo = Split-Path $PSScriptRoot -Parent

$props = Get-Content (Join-Path $repo 'mod\gradle.properties')
function Prop($name) { (($props | Where-Object { $_ -match "^$name=" }) -split '=', 2)[1].Trim() }
$version = Prop 'version'
$fabricApi = Prop 'fabric_api_version'

# A separate target dir, so a bridge that an MCP client is running does not block the build.
$bridgeTarget = Join-Path $repo 'bridge\target\package'
if (-not $SkipBuild) {
    Push-Location (Join-Path $repo 'mod'); try { & .\gradlew.bat build -q; if ($LASTEXITCODE) { throw 'gradle build failed' } } finally { Pop-Location }
    Push-Location (Join-Path $repo 'bridge'); try { & cargo build --release --target-dir $bridgeTarget; if ($LASTEXITCODE) { throw 'cargo build failed' } } finally { Pop-Location }
}

$modJar = Join-Path $repo "mod\build\libs\mcmcp-$version.jar"
$bridge = Join-Path $bridgeTarget 'release\mc-mcp-bridge.exe'
$apiJar = Get-ChildItem (Join-Path $env:USERPROFILE '.gradle\caches\modules-2\files-2.1\net.fabricmc.fabric-api\fabric-api') -Recurse -Filter "fabric-api-$fabricApi.jar" |
    Select-Object -First 1
foreach ($f in @($modJar, $bridge)) { if (-not (Test-Path $f)) { throw "missing $f" } }
if (-not $apiJar) { throw "Fabric API $fabricApi not in the Gradle cache; run the mod build first" }

$name = "mc-mcp-dsh-windows-$version"
$dist = Join-Path $repo 'dist'
$stage = Join-Path $dist $name
if (Test-Path $stage) { Remove-Item -Recurse -Force $stage }
New-Item -ItemType Directory -Force (Join-Path $stage 'mods'), (Join-Path $stage 'bridge') | Out-Null

Copy-Item (Join-Path $PSScriptRoot 'dsh-windows\*') $stage
Copy-Item $modJar (Join-Path $stage 'mods')
Copy-Item $apiJar.FullName (Join-Path $stage 'mods')
Copy-Item $bridge (Join-Path $stage 'bridge')
Copy-Item -Recurse (Join-Path $repo 'dsh-plugin') (Join-Path $stage 'dsh-plugin-mc-mcp')

$zip = Join-Path $dist "$name.zip"
if (Test-Path $zip) { Remove-Item -Force $zip }
# Windows PowerShell's Compress-Archive writes backslash paths; bsdtar (Windows 10+) does not.
$entries = Get-ChildItem $stage | ForEach-Object { $_.Name }
& (Join-Path $env:SystemRoot 'System32\tar.exe') -a -c -f $zip -C $stage @entries
if ($LASTEXITCODE) { throw 'zip failed' }
Write-Host "Built $zip"
Get-ChildItem $stage -Recurse -File | ForEach-Object { '  ' + $_.FullName.Substring($stage.Length + 1) + "  ($([math]::Round($_.Length / 1KB)) KB)" }
