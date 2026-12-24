import { globSync } from "node:fs";
import { test } from "node:test";

// Whole programs of the pages; they start their own server.
for (const script of globSync("scripts/**/*.ts", { cwd: import.meta.dirname })) {
  test(script, async () => {
    // [CLIENT-22, CLIENT-40]
    await import(`./${script}`);
  });
}
