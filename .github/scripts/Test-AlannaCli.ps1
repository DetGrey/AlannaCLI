param(
    [Parameter(Mandatory)] [string] $Launcher,
    [Parameter(Mandatory)] [string] $Version,
    [Parameter(Mandatory)] [string] $WorkDirectory
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true

$reportedVersion = (& $Launcher --version | Out-String).Trim()
if ($reportedVersion -ne "alanna version $Version") {
    throw "Expected Alanna $Version, found '$reportedVersion'"
}
& $Launcher --help | Out-Null

$fixture = Join-Path $PSScriptRoot '../../cli/src/test/resources/golden/planning/project'
$project = Join-Path $WorkDirectory "Alanna example $([guid]::NewGuid().ToString('N').Substring(0, 8))"
Copy-Item -LiteralPath $fixture -Destination $project -Recurse

Push-Location -LiteralPath $project
try {
    $screen = 'app/src/main/java/com/example/lifetogether/ui/feature/groceryList/GroceryListScreen.kt'
    $report = & $Launcher check $screen figma_designs/planning.json --json --no-cache | ConvertFrom-Json
    if ($report.status -ne 'ok') {
        throw "Offline validation returned status '$($report.status)'"
    }
    Write-Output "Alanna $Version passed the offline example."
} finally {
    Pop-Location
}
