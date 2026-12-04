# Generated from an Alanna release by the package-update workflow.
class Alanna < Formula
  desc "Compare Jetpack Compose screens with Figma designs"
  homepage "https://github.com/DetGrey/AlannaCLI"
  url "https://github.com/DetGrey/AlannaCLI/releases/download/v0.2.2/alanna-0.2.2.zip"
  version "0.2.2"
  sha256 "3d0ffaada36e1a4ecccf0643ff3ebae23fe2c0518c703eb92cb273be0f469c4b"
  license "Apache-2.0"

  depends_on :macos
  depends_on "openjdk@21"

  def install
    libexec.install Dir["*"]
    (bin/"alanna").write_env_script libexec/"bin/alanna", Language::Java.java_home_env("21")
  end

  test do
    assert_match "alanna version #{version}", shell_output("#{bin}/alanna --version")
  end
end
