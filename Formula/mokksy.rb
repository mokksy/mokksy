class Mokksy < Formula
  desc "Mock server for LLM and agent APIs, with SSE streaming"
  homepage "https://mokksy.dev"
  license "Elastic-2.0"

  # Begin stable release
  version "1.0.0-alpha.1"

  on_macos do
    on_arm do
      url "https://github.com/mokksy/mokksy/releases/download/1.0.0-alpha.1/mokksy-1.0.0-alpha.1-macos-aarch64.tar.gz"
      sha256 "46f86fdf38848242681e6954f2976532ce5fc4f2cfdb4b33ac2d10e985f984d2"
    end
  end

  on_linux do
    on_arm do
      url "https://github.com/mokksy/mokksy/releases/download/1.0.0-alpha.1/mokksy-1.0.0-alpha.1-linux-aarch64.tar.gz"
      sha256 "01746d8b36ece1fead3d1f2d92973c903294065c8b83f442f652d5809f8f4459"
    end
    on_intel do
      url "https://github.com/mokksy/mokksy/releases/download/1.0.0-alpha.1/mokksy-1.0.0-alpha.1-linux-x86_64.tar.gz"
      sha256 "f62d1d8b581ed89bea2a67fb31d0936e31a7298bca15a5544a795148c39638e7"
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
