[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)][string] $VersionName,
    [Parameter(Mandatory = $true)][int] $VersionCode,
    [ValidateSet('navsdk')][string] $Flavor = 'navsdk',
    [switch] $Build
)

$ErrorActionPreference = 'Stop'
if (-not $Build) {
    Write-Host '預演完成。加上 -Build 才會在本機產出並驗證已簽章的 APK。'
    return
}

$root = Split-Path $PSScriptRoot -Parent
$gradleFile = Join-Path $root 'app/build.gradle.kts'
if (-not ([IO.File]::ReadAllText($gradleFile).Contains('val publicEdition = true'))) {
    throw '只可在匯出的公開版執行此腳本。'
}

$propertiesFile = Join-Path $root 'local.properties'
if (-not (Test-Path -LiteralPath $propertiesFile -PathType Leaf)) { throw '找不到 local.properties。' }

$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { $env:ANDROID_SDK_ROOT }
if (-not $sdk) { throw '請指定 ANDROID_HOME。' }
$signer = Get-ChildItem -Path (Join-Path $sdk 'build-tools/*/apksigner.bat') -File |
    Sort-Object { [version]$_.Directory.Name.Split('-')[0] } -Descending | Select-Object -First 1
if (-not $signer) { throw '找不到 Android SDK 的 apksigner。' }

& (Join-Path $PSScriptRoot 'build-release.ps1') -VersionName $VersionName -VersionCode $VersionCode -Flavor $Flavor
if ($LASTEXITCODE -ne 0) { throw 'Release APK 建置失敗。' }

Add-Type -AssemblyName System.IO.Compression.FileSystem
$dist = Join-Path $root "dist/v$VersionName"
$names = @($Flavor)
$forbidden = @(('ghp' + '_'), ('github' + '_pat_'), ('com.' + 'ray.motonav'), ('com/' + 'ray/motonav'))
$verified = foreach ($name in $names) {
    $fileName = "motonav-$name-v$VersionName-vc$VersionCode.apk"
    $apk = Join-Path $dist $fileName
    & $signer.FullName verify --print-certs $apk
    if ($LASTEXITCODE -ne 0) { throw "APK 簽章驗證失敗：$fileName" }

    $zip = [IO.Compression.ZipFile]::OpenRead($apk)
    try {
        foreach ($entry in $zip.Entries) {
            $stream = $entry.Open()
            $buffer = [IO.MemoryStream]::new()
            try {
                $stream.CopyTo($buffer)
                $bytes = $buffer.ToArray()
                $ascii = [Text.Encoding]::ASCII.GetString($bytes)
                $utf16 = [Text.Encoding]::Unicode.GetString($bytes)
                $utf16Odd = if ($bytes.Length -gt 1) { [Text.Encoding]::Unicode.GetString($bytes, 1, $bytes.Length - 1) } else { '' }
                foreach ($marker in $forbidden) {
                    if ($entry.FullName.Contains($marker) -or $ascii.Contains($marker) -or
                        $utf16.Contains($marker) -or $utf16Odd.Contains($marker)) {
                        throw "APK 含禁用標記，請保留在本機：$fileName"
                    }
                }
            } finally {
                $buffer.Dispose()
                $stream.Dispose()
            }
        }
    } finally {
        $zip.Dispose()
    }
    $hash = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash.ToLowerInvariant()
    "$hash  $fileName"
}
[IO.File]::WriteAllText((Join-Path $dist 'sha256sums.txt'), ($verified -join "`n") + "`n", [Text.UTF8Encoding]::new($false))
Write-Host "APK 簽章、內容與 SHA-256 驗證完成：$dist"

# 核准後可將 APK 與 sha256sums.txt 手動加入公開的 APK 發行倉庫。
