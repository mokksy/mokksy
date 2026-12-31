import { after, test as nodeTest, type TestContext } from "node:test";
import { fileURLToPath } from "node:url";
import { Mokksy, type MokksyScope } from "@mokksy/mokksy";

// Share the server and give each example its own scope.
/** For a test that needs more scopes than the one it is given. */
export const server = await Mokksy.open({
  binary: process.env.MOKKSY_BIN ?? fileURLToPath(new URL("../../rust/target/debug/mokksy", import.meta.url)),
});

after(() => server.close());

export function test(name: string, run: (mokksy: MokksyScope, context: TestContext) => Promise<void>): void {
  nodeTest(name, async (context) => {
    const scope = server.scope();
    try {
      await run(scope, context);
    } finally {
      context.after(async () => {
        try {
          await scope.verifyNoUnexpectedRequests();
        } finally {
          await scope.close();
        }
      });
    }
  });
}
