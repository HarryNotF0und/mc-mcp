# MC-MCP installer for DeepSeek Harness (Windows).
# Installs the bridge and the Harness plugin under %USERPROFILE%\.mcmcp and the mod into a
# Minecraft 1.21.1 Fabric mods folder. Run through install.cmd.
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

$here = $PSScriptRoot
$userHome = $env:USERPROFILE
$root = Join-Path $userHome '.mcmcp'
$binDir = Join-Path $root 'bin'
$pluginDir = Join-Path $root 'dsh-plugin-mc-mcp'

function Step($text) { Write-Host ''; Write-Host "== $text" -ForegroundColor Cyan }
function Fail($text) { Write-Host ''; Write-Host "安装失败：$text" -ForegroundColor Red; exit 1 }

Write-Host 'MC-MCP 安装程序（DeepSeek Harness 版）' -ForegroundColor Green

# ---------------------------------------------------------------- 1. bridge
Step '1/3 安装 bridge'
New-Item -ItemType Directory -Force $binDir | Out-Null
$bridgeSrc = Join-Path $here 'bridge\mc-mcp-bridge.exe'
$bridgeDst = Join-Path $binDir 'mc-mcp-bridge.exe'
try {
    Copy-Item $bridgeSrc $bridgeDst -Force
} catch {
    Fail "无法写入 $bridgeDst。它可能正在被 DeepSeek Harness 使用：请完全退出 Harness（包括托盘图标）后重新运行。"
}
Write-Host "  $bridgeDst"

# ---------------------------------------------------------------- 2. plugin
Step '2/3 安装 DeepSeek Harness 插件文件'
if (Test-Path $pluginDir) { Remove-Item -Recurse -Force $pluginDir }
Copy-Item -Recurse (Join-Path $here 'dsh-plugin-mc-mcp') $pluginDir
Write-Host "  $pluginDir"

# ---------------------------------------------------------------- 3. mod
Step '3/3 安装 Minecraft 模组'
$mcDir = Join-Path $env:APPDATA '.minecraft'
$candidates = New-Object System.Collections.Generic.List[string]
$hasFabric = $false
if (Test-Path (Join-Path $mcDir 'versions')) {
    foreach ($v in Get-ChildItem (Join-Path $mcDir 'versions') -Directory) {
        $json = Join-Path $v.FullName ($v.Name + '.json')
        if (-not (Test-Path $json)) { continue }
        $text = Get-Content $json -Raw -Encoding UTF8
        if ($text -match 'fabric' -and $text -match '1\.21\.1') {
            $hasFabric = $true
            # Launchers with version isolation (PCL, HMCL, ...) load mods from versions\<name>\mods.
            $candidates.Add((Join-Path $v.FullName 'mods'))
        }
    }
}
$candidates.Add((Join-Path $mcDir 'mods'))

if (-not $hasFabric) {
    Write-Host "  在 $mcDir 里没有找到 Minecraft 1.21.1 的 Fabric 版本。" -ForegroundColor Yellow
    Write-Host '  如果还没装，请先用 Fabric 安装器安装：https://fabricmc.net/use/installer/ （选 1.21.1）' -ForegroundColor Yellow
    Write-Host '  如果你的启动器把游戏放在别的位置，下面选"手动输入"。' -ForegroundColor Yellow
}

Write-Host '  把模组装到哪个 mods 文件夹？'
for ($i = 0; $i -lt $candidates.Count; $i++) {
    $mark = if (Test-Path $candidates[$i]) { '' } else { '（尚不存在，会新建）' }
    Write-Host ("  [{0}] {1} {2}" -f ($i + 1), $candidates[$i], $mark)
}
Write-Host '  [m] 手动输入路径'
Write-Host '  [s] 跳过（我自己放模组）'
$choice = Read-Host '  请选择（直接回车 = 1）'
if ([string]::IsNullOrWhiteSpace($choice)) { $choice = '1' }

$modsDir = $null
if ($choice -eq 's') {
    Write-Host '  已跳过。请把 mods 文件夹里的两个 jar 自己放进游戏的 mods 文件夹。'
} elseif ($choice -eq 'm') {
    $p = (Read-Host '  输入游戏目录或 mods 文件夹路径').Trim('"', ' ')
    if ((Split-Path $p -Leaf) -ieq 'mods') { $modsDir = $p } else { $modsDir = Join-Path $p 'mods' }
} elseif ($choice -match '^\d+$' -and [int]$choice -ge 1 -and [int]$choice -le $candidates.Count) {
    $modsDir = $candidates[[int]$choice - 1]
} else {
    Fail "无效的选择：$choice"
}

if ($modsDir) {
    New-Item -ItemType Directory -Force $modsDir | Out-Null
    Get-ChildItem $modsDir -Filter 'mcmcp-*.jar' -ErrorAction SilentlyContinue | ForEach-Object {
        Write-Host "  删除旧版本 $($_.Name)"
        Remove-Item $_.FullName -Force
    }
    $modJar = Get-ChildItem (Join-Path $here 'mods') -Filter 'mcmcp-*.jar' | Select-Object -First 1
    Copy-Item $modJar.FullName $modsDir -Force
    Write-Host "  已复制 $($modJar.Name)"
    $existingApi = Get-ChildItem $modsDir -Filter 'fabric-api-*.jar' -ErrorAction SilentlyContinue
    if ($existingApi) {
        Write-Host "  已有 Fabric API（$($existingApi[0].Name)），不再复制"
    } else {
        $apiJar = Get-ChildItem (Join-Path $here 'mods') -Filter 'fabric-api-*.jar' | Select-Object -First 1
        Copy-Item $apiJar.FullName $modsDir -Force
        Write-Host "  已复制 $($apiJar.Name)"
    }
    Write-Host "  -> $modsDir"
}

# ---------------------------------------------------------------- done
try { Set-Clipboard -Value $pluginDir } catch { }
Write-Host ''
Write-Host '文件已安装。还差最后一步，在 DeepSeek Harness 里添加插件：' -ForegroundColor Green
Write-Host '  1. 打开 DeepSeek Harness -> 插件 -> 添加插件'
Write-Host '  2. 粘贴下面这个路径（已复制到剪贴板），点"安装"：'
Write-Host "       $pluginDir" -ForegroundColor Yellow
Write-Host '  3. 启动 Minecraft 1.21.1（Fabric），进入一个世界'
Write-Host '  4. 在 Harness 里新建会话，让它"检查一下 Minecraft 连接"'
Write-Host ''
Write-Host '以后升级：退出 Harness 后重新运行本安装程序即可，不用再次添加插件。'
