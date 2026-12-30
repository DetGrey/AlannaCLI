# Windows PowerShell launcher for a vendored copy of Alanna CLI (see distribution/vendor.sh).
# Usage from the repository root:  .\alanna.ps1 check <ComposeFile.kt> <design-target> [options]
# Lookup order for Java: JAVA_HOME, Android Studio's bundled runtime (JBR), then java on PATH.
$ErrorActionPreference = "Stop"

$alannaScript = Join-Path $PSScriptRoot "tools\alanna\bin\alanna.ps1"
if (-not (Test-Path -LiteralPath $alannaScript)) {
    [Console]::Error.WriteLine("alanna: tools\alanna\bin\alanna.ps1 is missing next to this launcher.")
    exit 2
}

function Test-UsableJavaHome([string]$homeDir) {
    if ([string]::IsNullOrWhiteSpace($homeDir)) { return $false }
    $javaExe = Join-Path ($homeDir.Trim('"')) "bin\java.exe"
    if (-not (Test-Path -LiteralPath $javaExe)) { return $false }
    & $javaExe -version *> $null
    return ($LASTEXITCODE -eq 0)
}

$savedJavaHome = $env:JAVA_HOME
$found = $false

if (Test-UsableJavaHome $env:JAVA_HOME) {
    $found = $true
} else {
    $jbrCandidates = @(
        (Join-Path $env:ProgramFiles "Android\Android Studio\jbr"),
        (Join-Path $env:LOCALAPPDATA "Programs\Android Studio\jbr")
    )
    foreach ($candidate in $jbrCandidates) {
        if (Test-UsableJavaHome $candidate) {
            $env:JAVA_HOME = $candidate
            $found = $true
            break
        }
    }
}

if (-not $found) {
    $env:JAVA_HOME = $null
    $javaOnPath = Get-Command "java.exe" -ErrorAction SilentlyContinue
    if ($javaOnPath) {
        & $javaOnPath.Source -version *> $null
        if ($LASTEXITCODE -eq 0) { $found = $true }
    }
}

if (-not $found) {
    $env:JAVA_HOME = $savedJavaHome
    [Console]::Error.WriteLine("alanna: could not find a working Java 17 or newer.")
    [Console]::Error.WriteLine("  Checked JAVA_HOME, Android Studio's bundled runtime and java on PATH.")
    exit 2
}

try {
    & $alannaScript @args
    exit $LASTEXITCODE
} finally {
    $env:JAVA_HOME = $savedJavaHome
}
