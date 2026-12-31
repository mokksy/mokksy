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
  if (!m.MokksyServer || !m.MokksyClient || !m.GeminiStub || m.geminiPath('m') !== '/v1/models/m') process.exit(1);
  console.log('ok: ' + Object.keys(m).join(', '));
})"
platform=$(node -p '({linux:"linux",darwin:"macos",win32:"windows"})[process.platform] + "-" + ({x64:"x86_64",arm64:"aarch64"})[process.arch]')
exe=$(node -p 'process.platform === "win32" ? "mokksy.exe" : "mokksy"')
binary="node_modules/@mokksy/mokksy/binaries/$platform/$exe"
if [ "${MOKKSY_PACKAGE_TEST:-0}" = 1 ] || [ -f "$pkg/binaries/$platform/$exe" ]; then
  test -x "$binary"
  env -u MOKKSY_BIN node --input-type=module -e '
    // [CLIENT-13]
    import { MokksyServer } from "@mokksy/mokksy";
    const server = await MokksyServer.start();
    try {
      const response = await fetch(`${server.baseUrl}/__mokksy/health`);
      if (!response.ok) throw new Error(`Health check failed: ${response.status}`);
    } finally {
      await server.close();
    }
  '
fi
# the shipped declarations must typecheck for a consumer
ln -s "$pkg/../node_modules/@types" node_modules/@types
cat > a.ts <<'TS'
import { geminiPath, GeminiStub, MokksyClient, MokksyServer, type GeminiVertex } from "@mokksy/mokksy";
export const s: typeof MokksyServer = MokksyServer;
class Special extends GeminiStub { special() { return this.matchEquals("/special", "x"); } }
class Client extends MokksyClient {
  override gemini(model: string, apiVersion?: string, vertex?: GeminiVertex): Special {
    return new Special(this, geminiPath(model, apiVersion, vertex), model);
  }
}
// the subclass type survives the inherited fluent calls
export const stub: Special = new Client("http://localhost", "id").gemini("m").temperature(0.5).special();
TS
"$pkg/../node_modules/.bin/tsc" --noEmit --module nodenext --moduleResolution nodenext --target esnext --strict --skipLibCheck false a.ts
