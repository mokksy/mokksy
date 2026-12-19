import assert from "node:assert/strict";
import { test } from "node:test";
import { execFileSync } from "node:child_process";
import { fileURLToPath } from "node:url";

test("the packed tarball imports and typechecks outside the workspace", { timeout: 120_000 }, () => {
  // [CLIENT-64]
  assert.doesNotThrow(() => {
    execFileSync("npm", ["run", "test:package", "-w", "mokksy"], {
      cwd: fileURLToPath(new URL("../..", import.meta.url)),
      stdio: "inherit",
    });
  });
});
