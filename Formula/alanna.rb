# Generated from an Alanna release by the package-update workflow.
class Alanna < Formula
  desc "Compare Jetpack Compose screens with Figma designs"
  homepage "https://github.com/DetGrey/AlannaCLI"
  url "https://github.com/DetGrey/AlannaCLI/releases/download/v0.7.0/alanna-0.7.0.zip"
  version "0.7.0"
  sha256 "03a8b6fc86ec093930b8325a0ec151308b4e2ab85da0c3e448c1e96899185876"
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
