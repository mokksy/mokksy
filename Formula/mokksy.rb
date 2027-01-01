class Mokksy < Formula
  desc "Mock server for LLM and agent APIs, with SSE streaming"
  homepage "https://mokksy.dev"
  license "Apache-2.0"

  # Begin stable release
  version "1.0.0-alpha.3"

  on_macos do
    on_arm do
      url "https://github.com/mokksy/mokksy/releases/download/1.0.0-alpha.3/mokksy-1.0.0-alpha.3-macos-aarch64.tar.gz"
      sha256 "96a50f68f2db8c9bc2dd1a4b96234602c2c3272865eccd1afd53d419bbfbfb2b"
    end
  end

  on_linux do
    on_arm do
      url "https://github.com/mokksy/mokksy/releases/download/1.0.0-alpha.3/mokksy-1.0.0-alpha.3-linux-aarch64.tar.gz"
      sha256 "1539613b3a696a4a1a3d00091a3f1439a422370ceca3fa8e98709d08476c4922"
    end
    on_intel do
      url "https://github.com/mokksy/mokksy/releases/download/1.0.0-alpha.3/mokksy-1.0.0-alpha.3-linux-x86_64.tar.gz"
      sha256 "52c7adeca9cecf1e1837d963d853e61640fc9996617421ba795031c1d72fc9a3"
    end
  end

  # End stable release

  # builds the default branch from source
  head do
    url "https://github.com/mokksy/mokksy.git", branch: "main"
    depends_on "rust" => :build
  end

  def install
    if build.head?
      system "cargo", "install", *std_cargo_args(path: "rust/crates/mokksy")
    else
      bin.install "mokksy"
    end
  end

  test do
    assert_match "mokksy", shell_output("#{bin}/mokksy --version")
  end
end
