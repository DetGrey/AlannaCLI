param(
    [Parameter(Mandatory)] [string] $Repository,
    [Parameter(Mandatory)] [string] $Tag,
    [Parameter(Mandatory)] [string] $AssetDirectory,
    [Parameter(Mandatory)] [string] $OutputDirectory
)

$ErrorActionPreference = 'Stop'

if ($Repository -cnotmatch '^[A-Za-z0-9-]+/[A-Za-z0-9_.-]+$') {
    throw "Invalid GitHub repository: $Repository"
}
if ($Tag -cnotmatch '^v[0-9]+\.[0-9]+\.[0-9]+(-[A-Za-z0-9]+([.-][A-Za-z0-9]+)*)?$') {
    throw "Invalid Alanna release tag: $Tag"
}

$version = $Tag.Substring(1)
$distribution = "alanna-$version"
$asset = "$distribution.zip"
$archive = Join-Path $AssetDirectory $asset
$checksum = (Get-Content -Raw -LiteralPath "$archive.sha256").Trim()
if ((Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash -ne $checksum) {
    throw "SHA-256 mismatch for $archive"
}
$checksum = $checksum.ToLowerInvariant()
$homepage = "https://github.com/$Repository"
$url = "$homepage/releases/download/$Tag/$asset"
$description = 'Compare Jetpack Compose screens with Figma and Penpot designs'

$formula = @"
# Generated from an Alanna release by the package-update workflow.
class Alanna < Formula
  desc "$description"
  homepage "$homepage"
  url "$url"
  version "$version"
  sha256 "$checksum"
  license "Apache-2.0"

  depends_on :macos
  depends_on "openjdk@21"

  def install
    libexec.install Dir["*"]
    (libexec/"lib/alanna-install-channel.txt").write("homebrew\n")
    (bin/"alanna").write_env_script libexec/"bin/alanna", Language::Java.java_home_env("21")
  end

  test do
    assert_match "alanna version #{version}", shell_output("#{bin}/alanna --version")
  end
end
"@

$manifest = [ordered]@{
    version = $version
    description = $description
    homepage = $homepage
    license = 'Apache-2.0'
    depends = 'java/temurin21-jre'
    url = $url
    hash = $checksum
    extract_dir = $distribution
    pre_install = 'Set-Content -LiteralPath (Join-Path $dir "lib\alanna-install-channel.txt") -Value "scoop" -Encoding ASCII -ErrorAction Stop'
    bin = 'bin\alanna.ps1'
}

$formulaDirectory = Join-Path $OutputDirectory 'Formula'
$bucketDirectory = Join-Path $OutputDirectory 'bucket'
New-Item -ItemType Directory -Path $formulaDirectory, $bucketDirectory -Force | Out-Null
Set-Content -LiteralPath (Join-Path $formulaDirectory 'alanna.rb') -Value $formula -Encoding utf8NoBOM
$manifest | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $bucketDirectory 'alanna.json') -Encoding utf8NoBOM
