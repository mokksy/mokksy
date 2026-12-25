class Mokksy < Formula
  desc "Mock server for LLM and agent APIs, with SSE streaming"
  homepage "https://mokksy.dev"
  license "Apache-2.0"

  # Begin stable release
  version "1.0.0-alpha.2"

  on_macos do
    on_arm do
      url "https://github.com/mokksy/mokksy/releases/download/1.0.0-alpha.2/mokksy-1.0.0-alpha.2-macos-aarch64.tar.gz"
      sha256 "716a07f6863336ddc4e0fc8da2d09563f745289d1a43e0bab6570e1d9725766e"
    end
  end

  on_linux do
    on_arm do
      url "https://github.com/mokksy/mokksy/releases/download/1.0.0-alpha.2/mokksy-1.0.0-alpha.2-linux-aarch64.tar.gz"
      sha256 "19230b5adaa8fdc12c032bc9d2ace2771336d95f0806d7c05ea17cdc08e7b0a1"
    end
    on_intel do
      url "https://github.com/mokksy/mokksy/releases/download/1.0.0-alpha.2/mokksy-1.0.0-alpha.2-linux-x86_64.tar.gz"
      sha256 "36faf9eaad0c9eea83527eb0b48c3dc276426daf9e068774a1a43b6a87d8a965"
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
