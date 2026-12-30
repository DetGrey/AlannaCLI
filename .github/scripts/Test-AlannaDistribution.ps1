param(
    [Parameter(Mandatory)] [string] $Archive,
    [Parameter(Mandatory)] [string] $Version,
    [Parameter(Mandatory)] [string] $WorkDirectory
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true

$archivePath = (Resolve-Path -LiteralPath $Archive).Path
$checksum = (Get-Content -Raw -LiteralPath "$archivePath.sha256").Trim()
if ((Get-FileHash -LiteralPath $archivePath -Algorithm SHA256).Hash -ne $checksum) {
    throw "SHA-256 mismatch for $archivePath"
}

$work = New-Item -ItemType Directory -Path (Join-Path $WorkDirectory "Alanna release $([guid]::NewGuid())")
$distributionDirectory = Join-Path $work.FullName 'Alanna distribution'
if ($IsWindows) {
    Expand-Archive -LiteralPath $archivePath -DestinationPath $distributionDirectory
} else {
    unzip -q $archivePath -d $distributionDirectory
}
$distribution = Join-Path $distributionDirectory "alanna-$Version"
foreach ($file in 'LICENSE', 'NOTICE', 'bin/alanna', 'bin/alanna.bat', 'bin/alanna.ps1') {
    if (-not (Test-Path -LiteralPath (Join-Path $distribution $file) -PathType Leaf)) {
        throw "The distribution is missing $file"
    }
}

$launcherName = if ($IsWindows) { 'alanna.ps1' } else { 'alanna' }
$launcher = Join-Path $distribution "bin/$launcherName"
& (Join-Path $PSScriptRoot 'Test-AlannaCli.ps1') -Launcher $launcher -Version $Version -WorkDirectory $work.FullName
