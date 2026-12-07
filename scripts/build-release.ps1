<#
.SYNOPSIS
  MotoNav 一鍵打包：產出個人固定簽章的 Release APK 與 sha256sums.txt。
.EXAMPLE
  .\scripts\build-release.ps1 -VersionName "1.3.0" -VersionCode 2 -Flavor navsdk
.EXAMPLE
  .\scripts\build-release.ps1 -VersionName "1.3.0" -VersionCode 2 -Flavor all
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string]$VersionName,
    [Parameter(Mandatory = $true)][string]$VersionCode,
    [ValidateSet('navsdk', 'fallback', 'all')][string]$Flavor = 'all'
)

$ErrorActionPreference = 'Stop'

function Stop-Build([string]$Message) {
    Write-Host "打包中止：$Message" -ForegroundColor Red
    exit 1
}

if ($VersionName -cnotmatch '^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(-[0-9A-Za-z-]+(\.[0-9A-Za-z-]+)*)?$') {
    Stop-Build "-VersionName 必須是 SemVer 格式且不含前導 v（例如 1.3.0 或 1.3.0-m2.2），目前為「$VersionName」"
}
$code = 0
if (-not [int]::TryParse($VersionCode, [ref]$code) -or $code -le 0) {
    Stop-Build "-VersionCode 必須是正整數，目前為「$VersionCode」"
}

$root = Split-Path -Parent $PSScriptRoot
$propertiesPath = Join-Path $root 'local.properties'
if (-not (Test-Path -LiteralPath $propertiesPath)) {
    Stop-Build "找不到 local.properties（請參考 local.properties.example 建立）"
}

# 讀取 Java properties（只取用需要的欄位，任何密碼與金鑰都不輸出到畫面）
$properties = @{}
foreach ($line in [System.IO.File]::ReadAllLines($propertiesPath, [System.Text.Encoding]::UTF8)) {
    if ($line -match '^\s*([^#!=:\s]+)\s*[=:]\s*(.*)$') {
        $key = $Matches[1]
        $properties[$key] = ($Matches[2].Trim() -replace '\\(.)', '$1')
    }
}

function Get-Setting([string]$Name) {
    $value = [string]$properties[$Name]
    if ($value.StartsWith('YOUR_', [System.StringComparison]::OrdinalIgnoreCase)) { return '' }
    return $value
}

$required = 'SIGNING_STORE_FILE', 'SIGNING_STORE_PASSWORD', 'SIGNING_KEY_ALIAS', 'SIGNING_KEY_PASSWORD'
$missing = @($required | Where-Object { -not (Get-Setting $_) })
if ($missing.Count -gt 0) {
    Stop-Build "local.properties 缺少必填欄位：$($missing -join '、')（缺簽章會發出無法覆蓋安裝的壞包）"
}

$storeFile = Get-Setting 'SIGNING_STORE_FILE'
if (-not [System.IO.Path]::IsPathRooted($storeFile)) { $storeFile = Join-Path $root $storeFile }
if (-not (Test-Path -LiteralPath $storeFile -PathType Leaf)) {
    Stop-Build "SIGNING_STORE_FILE 指向的金鑰檔不存在：$storeFile"
}

if ($Flavor -eq 'all') { $flavors = @('navsdk', 'fallback') } else { $flavors = @($Flavor) }

$gradleArgs = @()
foreach ($name in $flavors) {
    $title = $name.Substring(0, 1).ToUpperInvariant() + $name.Substring(1)
    $gradleArgs += ":app:assemble${title}Release"
    # 清掉上次的輸出，避免誤拿舊 APK
    $oldOutput = Join-Path $root "app\build\outputs\apk\$name\release"
    if (Test-Path -LiteralPath $oldOutput) { Remove-Item -LiteralPath $oldOutput -Recurse -Force }
}
$gradleArgs += "-Pmotonav.versionName=$VersionName"
$gradleArgs += "-Pmotonav.versionCode=$code"

Push-Location -LiteralPath $root
try {
    & (Join-Path $root 'gradlew.bat') @gradleArgs
    if ($LASTEXITCODE -ne 0) { Stop-Build "Gradle 建置失敗（exit $LASTEXITCODE）" }
}
finally {
    Pop-Location
}

$distRelative = "dist\v$VersionName"
$distDir = Join-Path $root $distRelative
New-Item -ItemType Directory -Force -Path $distDir | Out-Null
# 輸出目錄只保留本次產物，確保 sha256sums.txt 與 APK 一一對應
Get-ChildItem -LiteralPath $distDir -File |
    Where-Object { $_.Name -like 'motonav-*.apk' -or $_.Name -eq 'sha256sums.txt' } |
    Remove-Item -Force

$sums = New-Object System.Text.StringBuilder
$results = @()
foreach ($name in $flavors) {
    $source = Join-Path $root "app\build\outputs\apk\$name\release\app-$name-release.apk"
    if (-not (Test-Path -LiteralPath $source)) { Stop-Build "找不到已簽章的 APK：$source" }
    $fileName = "motonav-$name-v$VersionName-vc$code.apk"
    $target = Join-Path $distDir $fileName
    Copy-Item -LiteralPath $source -Destination $target -Force
    $hash = (Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash.ToLowerInvariant()
    [void]$sums.Append("$hash  $fileName`n")
    $results += [pscustomobject]@{ Name = $fileName; Size = (Get-Item -LiteralPath $target).Length; Sha256 = $hash }
}

$sumsPath = Join-Path $distDir 'sha256sums.txt'
[System.IO.File]::WriteAllText($sumsPath, $sums.ToString(), (New-Object System.Text.UTF8Encoding($false)))

Write-Host ""
Write-Host "打包完成：$distDir" -ForegroundColor Green
foreach ($item in $results) {
    Write-Host ("  {0}  {1:N1} MB" -f $item.Name, ($item.Size / 1MB))
    Write-Host "    SHA-256: $($item.Sha256)"
}
Write-Host "  sha256sums.txt"

Write-Host ""
Write-Host "發布指令（GitHub CLI），或直接把檔案拖到 GitHub Release 網頁："
Write-Host "gh release create v$VersionName $distRelative\*.apk $distRelative\sha256sums.txt --repo owner/repo --title `"MotoNav v$VersionName`" --generate-notes"
