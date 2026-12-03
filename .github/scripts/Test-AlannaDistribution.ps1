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
foreach ($file in 'LICENSE', 'NOTICE', 'bin/alanna', 'bin/alanna.bat') {
    if (-not (Test-Path -LiteralPath (Join-Path $distribution $file) -PathType Leaf)) {
        throw "The distribution is missing $file"
    }
}

$launcherName = if ($IsWindows) { 'alanna.bat' } else { 'alanna' }
$launcher = Join-Path $distribution "bin/$launcherName"
$reportedVersion = (& $launcher --version | Out-String).Trim()
if ($reportedVersion -ne "alanna version $Version") {
    throw "Expected Alanna $Version, found '$reportedVersion'"
}
& $launcher --help | Out-Null

$fixture = Join-Path $PSScriptRoot '../../cli/src/test/resources/golden/planning/project'
$project = Join-Path $work.FullName 'Example project'
Copy-Item -LiteralPath $fixture -Destination $project -Recurse

Push-Location -LiteralPath $project
try {
    $screen = 'app/src/main/java/com/example/lifetogether/ui/feature/groceryList/GroceryListScreen.kt'
    $report = & $launcher $screen figma_designs/planning.json --json --no-cache | ConvertFrom-Json
    if ($report.status -ne 'ok') {
        throw "Offline validation returned status '$($report.status)'"
    }
} finally {
    Pop-Location
}
