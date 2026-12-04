# Generated from an Alanna release by the package-update workflow.
class Alanna < Formula
  desc "Compare Jetpack Compose screens with Figma designs"
  homepage "https://github.com/DetGrey/AlannaCLI"
  url "https://github.com/DetGrey/AlannaCLI/releases/download/v0.4.0/alanna-0.4.0.zip"
  version "0.4.0"
  sha256 "ac8455be57c47904d1ae34a6de937c3b3d2945fbf5b0fcc6228bccfc227b2916"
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
