#!/bin/bash
# Builds the npm package with the server for all four platforms; `publish` also publishes it.
# Usage: bash scripts/npm-release.sh [publish]
# Publishing reads NPM_TOKEN, or asks for it.
set -euo pipefail
cd "$(dirname "$0")/.."

mode=${1:-build}
[ "$mode" = build ] || [ "$mode" = publish ] || { echo 'Usage: bash scripts/npm-release.sh [publish]' >&2; exit 1; }
if [ "$mode" = publish ] && { ! git diff --quiet || ! git diff --cached --quiet; }; then
  echo 'Commit tracked changes before publishing' >&2
  exit 1
fi

version=$(node -p "require('./typescript/mokksy/package.json').version")
[ "$version" = "$(sed -n 's/^version = "\(.*\)"/\1/p' rust/Cargo.toml | head -1)" ] \
  || { echo "typescript/mokksy/package.json ($version) does not match rust/Cargo.toml" >&2; exit 1; }
# a prerelease must not become `latest`
case $version in *-*) tag=alpha ;; *) tag=latest ;; esac

out=dist/npm-release
rm -rf "$out" typescript/mokksy/binaries
bash scripts/build-binaries.sh "$out" true linux-x86_64 linux-aarch64 windows-x86_64 macos-aarch64
cp -R "$out/dist" typescript/mokksy/binaries

(
  cd typescript
  npm ci --no-audit --no-fund
  MOKKSY_PACKAGE_TEST=1 npm run test:package -w mokksy
  npm pack -w mokksy --pack-destination "../$out"
)
tarball=$(ls "$out"/*.tgz)
echo "Built $tarball"
[ "$mode" = publish ] || exit 0

if [ -z "${NPM_TOKEN:-}" ]; then
  read -rsp "NPM_TOKEN to publish @mokksy/mokksy@$version with tag $tag (empty to abort): " NPM_TOKEN || true
  echo
fi
[ -n "${NPM_TOKEN:-}" ] || { echo 'No token, not published' >&2; exit 1; }
export NPM_TOKEN

# the config file only names the variable, so the token is never written to disk or passed as an argument
npmrc=$(mktemp)
trap 'rm -f "$npmrc"' EXIT
echo '//registry.npmjs.org/:_authToken=${NPM_TOKEN}' > "$npmrc"
npm publish "./$tarball" --userconfig "$npmrc" --registry https://registry.npmjs.org --tag "$tag" --access public
