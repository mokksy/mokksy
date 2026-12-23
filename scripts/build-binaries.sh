#!/bin/bash
# Builds the server into <out>/dist/<platform>/; with wheels=true also the Python wheels into <out>/wheels/<platform>/.
# Usage: bash scripts/build-binaries.sh <out> <wheels: true|false> <platform>...
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p "$1"
out=$(cd "$1" && pwd) wheels=$2
shift 2

# platform names must match jvm/mokksy-server/build.gradle.kts and ServerBinary.platform(); Linux is static musl, so it also runs on Alpine
# with wheels, maturin compiles (it brings the cross linkers) and the binary is taken out of the wheel: both ship the same bytes
for platform in "$@"; do
  ext="" wheel_args=()
  case $platform in
    linux-x86_64) target=x86_64-unknown-linux-musl ;;
    linux-aarch64) target=aarch64-unknown-linux-musl ;;
    windows-x86_64) target=x86_64-pc-windows-msvc ext=.exe ;;
    macos-aarch64) target=aarch64-apple-darwin ;;
    *) echo "unknown platform: $platform" >&2; exit 1 ;;
  esac
  rustup target add "$target"
  mkdir -p "$out/dist/$platform"
  if [ "$wheels" = true ]; then
    case $platform in linux-*) wheel_args=(--zig --compatibility musllinux_1_2 --compatibility manylinux_2_17 --compatibility pypi) ;; esac
    (cd python && uvx --from 'maturin[zig]>=1.9,<2' maturin build --release --locked --target "$target" \
      ${wheel_args[@]+"${wheel_args[@]}"} -o "$out/wheels/$platform")
    unzip -joq "$out/wheels/$platform"/*.whl "*.data/scripts/mokksy$ext" -d "$out/dist/$platform"
    chmod +x "$out/dist/$platform/mokksy$ext"
  else
    (cd rust && cargo build --release --locked -p mokksy --target "$target")
    cp "rust/target/$target/release/mokksy$ext" "$out/dist/$platform/"
  fi
done
