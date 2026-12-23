#!/bin/bash
# Downloads a release's server archives, checks them and unpacks each into <dest>/<platform>/.
# Usage: bash scripts/release-binaries.sh <tag> <dest>
set -euo pipefail
tag=$1 dest=$2
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

for platform in linux-x86_64 linux-aarch64 macos-aarch64 windows-x86_64; do
  ext=tar.gz
  if [ "$platform" = windows-x86_64 ]; then ext=zip; fi
  name=mokksy-$tag-$platform.$ext
  gh release download "$tag" -p "$name" -p "$name.sha256" -D "$tmp"
  (cd "$tmp" && sha256sum -c "$name.sha256")
  mkdir -p "$dest/$platform"
  if [ "$ext" = zip ]; then
    unzip -oq "$tmp/$name" mokksy.exe -d "$dest/$platform"
  else
    tar -xzf "$tmp/$name" -C "$dest/$platform" mokksy
  fi
done
