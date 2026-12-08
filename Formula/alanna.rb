# Generated from an Alanna release by the package-update workflow.
class Alanna < Formula
  desc "Compare Jetpack Compose screens with Figma designs"
  homepage "https://github.com/DetGrey/AlannaCLI"
  url "https://github.com/DetGrey/AlannaCLI/releases/download/v0.6.1/alanna-0.6.1.zip"
  version "0.6.1"
  sha256 "67eb37a550575cadbfaedc764525fb49a48a0f290291ce212e1dbcf390b2dfac"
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
