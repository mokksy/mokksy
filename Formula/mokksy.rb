class Mokksy < Formula
  desc "Mock server for LLM and agent APIs, with SSE streaming"
  homepage "https://mokksy.dev"
  license "Elastic-2.0"

  # Begin stable release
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
