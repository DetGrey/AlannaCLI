# PowerShell startup script for Alanna CLI on Windows.
# Invokes java.exe directly (without cmd.exe) so URLs containing '&' query separators
# (for example Penpot workspace links and Figma links with '&t=...') are passed intact.
$ErrorActionPreference = "Stop"

$appHome = Split-Path -Parent $PSScriptRoot
$javaExe = $null

if ($env:JAVA_HOME) {
    $candidate = Join-Path ($env:JAVA_HOME.Trim('"')) "bin\java.exe"
    if (-not (Test-Path -LiteralPath $candidate)) {
        [Console]::Error.WriteLine("")
        [Console]::Error.WriteLine("ERROR: JAVA_HOME is set to an invalid directory: $($env:JAVA_HOME)")
        [Console]::Error.WriteLine("")
        [Console]::Error.WriteLine("Please set the JAVA_HOME variable in your environment to match the")
        [Console]::Error.WriteLine("location of your Java installation.")
        exit 1
    }
    $javaExe = $candidate
} else {
    $cmd = Get-Command "java.exe" -ErrorAction SilentlyContinue
    if (-not $cmd) {
        [Console]::Error.WriteLine("")
        [Console]::Error.WriteLine("ERROR: JAVA_HOME is not set and no 'java' command could be found in your PATH.")
        [Console]::Error.WriteLine("")
        [Console]::Error.WriteLine("Please set the JAVA_HOME variable in your environment to match the")
        [Console]::Error.WriteLine("location of your Java installation.")
        exit 1
    }
    $javaExe = $cmd.Source
}

$jvmOpts = [System.Collections.Generic.List[string]]::new()
$jvmOpts.Add("-XX:TieredStopAtLevel=1")
$jvmOpts.Add("-XX:+UseSerialGC")

foreach ($extra in @($env:JAVA_OPTS, $env:ALANNA_OPTS)) {
    if (-not [string]::IsNullOrWhiteSpace($extra)) {
        foreach ($token in ($extra.Trim() -split '\s+')) {
            if ($token.Length -gt 0) {
                $jvmOpts.Add($token)
            }
        }
    }
}

$classpath = Join-Path $appHome "lib\*"
& $javaExe @jvmOpts -classpath $classpath alanna.cli.MainKt @args
exit $LASTEXITCODE
