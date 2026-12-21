# Generated from an Alanna release by the package-update workflow.
class Alanna < Formula
  desc "Compare Jetpack Compose screens with Figma designs"
  homepage "https://github.com/DetGrey/AlannaCLI"
  url "https://github.com/DetGrey/AlannaCLI/releases/download/v0.9.0/alanna-0.9.0.zip"
  version "0.9.0"
  sha256 "ea89dbe08e6e7dce51016e4674d862c3ac60fcb38a0e25c1ec63cd95ade5f432"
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
