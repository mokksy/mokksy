#!/bin/sh
# Installs the packed tarball outside the workspace and imports it from plain Node (see package.test.ts).
set -eu
pkg=$(cd "$(dirname "$0")/.." && pwd)
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
(cd "$pkg" && npm pack --ignore-scripts --silent --pack-destination "$tmp" >/dev/null)
cd "$tmp"
npm init -y >/dev/null
npm install --offline --silent --no-audit --no-fund ./*.tgz
node --input-type=module -e "
import('@mokksy/mokksy').then((m) => {
  if (!m.MokksyServer || !m.MokksyClient) process.exit(1);
  console.log('ok: ' + Object.keys(m).join(', '));
})"
# the shipped declarations must typecheck for a consumer
ln -s "$pkg/../node_modules/@types" node_modules/@types
echo 'import { MokksyServer } from "@mokksy/mokksy"; export const s: typeof MokksyServer = MokksyServer;' > a.ts
"$pkg/../node_modules/.bin/tsc" --noEmit --module nodenext --moduleResolution nodenext --target esnext --strict --skipLibCheck false a.ts
