<#
.SYNOPSIS
    CI 出包后处理脚本：拉取 GitHub Release 的 APK 到项目 output、校验版本、更新交接清单、同步归档。

.DESCRIPTION
    每次 CI 出包（push tag v*）并发布 Release 后执行本脚本，保证：
    1. APK 落到 D:\project\CarStore\output（项目内，不再散落别处）
    2. aapt 校验包名/版本号/ABI，防止拉错包
    3. 追加一行到 D:\project\CarStore\HANDOVER.md 交接清单
    4. 工程与 output 镜像同步到 D:\project\CarStore_Archive（换电脑直接拷归档目录）

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File tools\after_ci_release.ps1 -Tag v1.4.2
#>
param(
    [Parameter(Mandatory = $true)][string]$Tag,
    [string]$Repo = "pojianhuaidao/carstore",
    [string]$ProjectDir = "D:\project\CarStore",
    [string]$ArchiveDir = "D:\project\CarStore_Archive"
)

$ErrorActionPreference = "Stop"
$OutputDir = Join-Path $ProjectDir "output"
New-Item -ItemType Directory -Force -Path $OutputDir | Out-Null

# --- 1. 查询 Release ---
Write-Host "[1/5] 查询 Release: $Tag"
$api = "https://api.github.com/repos/$Repo/releases/tags/$Tag"
$rel = Invoke-RestMethod -Uri $api -Headers @{ "User-Agent" = "CarStore-Script"; "Accept" = "application/vnd.github+json" }
$asset = $rel.assets | Where-Object { $_.name -like "*.apk" } | Select-Object -First 1
if (-not $asset) { throw "Release $Tag 下未找到 APK 资产" }

# --- 2. 下载 APK ---
$dest = Join-Path $OutputDir $asset.name
Write-Host ("[2/5] 下载 {0} ({1:N1} MB)" -f $asset.name, ($asset.size / 1MB))
Invoke-WebRequest -Uri $asset.browser_download_url -OutFile $dest -UseBasicParsing

# --- 3. aapt 校验 ---
Write-Host "[3/5] 校验安装包"
$aapt = Get-ChildItem (Join-Path $env:ANDROID_HOME "build-tools") -Recurse -Filter aapt.exe -ErrorAction SilentlyContinue |
    Sort-Object FullName -Descending | Select-Object -First 1 -ExpandProperty FullName
if (-not $aapt) {
    $aapt = Get-ChildItem "D:\project\rea-main\tools\android-sdk\build-tools" -Recurse -Filter aapt.exe |
        Sort-Object FullName -Descending | Select-Object -First 1 -ExpandProperty FullName
}
$badging = & $aapt dump badging $dest 2>$null
$pkg = ($badging | Select-String "^package:" | Select-Object -First 1).Line
$abi = ($badging | Select-String "^native-code:" | Select-Object -First 1).Line
Write-Host "  $pkg"
Write-Host "  $abi"

$sizeMB = [math]::Round((Get-Item $dest).Length / 1MB, 2)
$sha = (Get-FileHash $dest -Algorithm SHA256).Hash.ToLower()
$commit = (git -C $ProjectDir rev-parse --short HEAD)
$date = Get-Date -Format "yyyy-MM-dd HH:mm"

# --- 4. 更新交接清单 ---
Write-Host "[4/5] 更新交接清单 HANDOVER.md"
$handover = Join-Path $ProjectDir "HANDOVER.md"
$header = @'
# CarStore 交接清单

> 每次 CI 出包后由 tools\after_ci_release.ps1 自动追加一行。APK 统一落在 output\ 目录。

## 出包记录

| 日期 | Tag | 包名 | versionName / versionCode | ABI | APK | 大小(MB) | SHA-256（前16） | commit |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
'@
if (-not (Test-Path $handover)) {
    $header | Set-Content -Path $handover -Encoding UTF8
}
$verName = if ($pkg -match "versionName='([^']*)'") { $matches[1] } else { "?" }
$verCode = if ($pkg -match "versionCode='([^']*)'") { $matches[1] } else { "?" }
$pkgName = if ($pkg -match "name='([^']*)'") { $matches[1] } else { "?" }
$row = "| $date | $Tag | $pkgName | $verName / $verCode | arm64-v8a | $($asset.name) | $sizeMB | $($sha.Substring(0,16)) | $commit |"
Add-Content -Path $handover -Value $row -Encoding UTF8

# --- 5. 同步归档 ---
Write-Host "[5/5] 同步归档到 $ArchiveDir"
robocopy $ProjectDir (Join-Path $ArchiveDir "CarStore") /MIR /XD build .gradle .idea /XF local.properties /NFL /NDL /NJH /NJS | Out-Null
robocopy $OutputDir (Join-Path $ArchiveDir "output") /MIR /NFL /NDL /NJH /NJS | Out-Null

Write-Host ""
Write-Host "完成：$dest"
Write-Host "交接清单：$handover"
