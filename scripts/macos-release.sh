#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."

[ "$(uname -sm)" = 'Darwin arm64' ] || { echo 'Apple Silicon macOS is required' >&2; exit 1; }
version=$(sed -n 's/^version = "\(.*\)"/\1/p' rust/Cargo.toml | head -1)
tag="v$version"
out="$PWD/dist/macos-release"
mkdir -p "$out"

if [ "${1:-}" = build ]; then
  (cd rust && cargo build --release --locked -p mokksy)
  bin=rust/target/release/mokksy
  [ "$("$bin" --version)" = "mokksy $version" ]
  codesign --force --sign - "$bin"
  codesign --verify "$bin"
  python3 scripts/notices.py > "$out/NOTICES"
  archive="mokksy-$version-macos-aarch64.tar.gz"
  tar -czf "$out/$archive" -C rust/target/release mokksy -C "$PWD" LICENSE -C "$out" NOTICES
  (cd "$out" && shasum -a 256 "$archive" > "$archive.sha256")
  (cd python && uvx --from 'maturin>=1.9,<2' maturin build --release --locked -o "$out")
  wheel=("$out"/mokksy-*.whl)
  [ "${#wheel[@]}" = 1 ] && [ -f "${wheel[0]}" ] || { echo 'Expected exactly one wheel in dist/macos-release' >&2; exit 1; }
  (cd python && MOKKSY_PACKAGE_TEST=1 MOKKSY_WHEEL="${wheel[0]}" uv run pytest tests/test_package.py -q)
elif [ "${1:-}" = upload ]; then
  [ "$(git rev-parse HEAD)" = "$(git rev-parse "refs/tags/$tag^{commit}")" ] || { echo "Check out $tag" >&2; exit 1; }
  remote=$(git ls-remote --exit-code origin "refs/tags/$tag" "refs/tags/$tag^{}" | tail -1 | cut -f1)
  [ "$remote" = "$(git rev-parse HEAD)" ] || { echo "The remote $tag does not match HEAD" >&2; exit 1; }
  if ! git diff --quiet || ! git diff --cached --quiet; then
    echo 'Commit tracked changes before building release artifacts' >&2
    exit 1
  fi
  [ "$(gh release view "$tag" --json isDraft --jq .isDraft)" = true ] || { echo "$tag must be a draft release" >&2; exit 1; }
  bash "$0" build
  [ "$(gh release view "$tag" --json isDraft --jq .isDraft)" = true ] || { echo "$tag is no longer a draft" >&2; exit 1; }
  gh release upload "$tag" "$out/mokksy-$version-macos-aarch64.tar.gz" "$out/mokksy-$version-macos-aarch64.tar.gz.sha256" "$out"/mokksy-*.whl --clobber
else
  echo "Usage: bash scripts/macos-release.sh build|upload" >&2
  exit 1
fi
