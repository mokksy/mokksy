import { after, test as nodeTest, type TestContext } from "node:test";
import { fileURLToPath } from "node:url";
import { MokksyClient } from "@mokksy/mokksy";

// Share the server and give each example its own scope.
const server = await MokksyClient.open({
  binary: process.env.MOKKSY_BIN ?? fileURLToPath(new URL("../../rust/target/debug/mokksy", import.meta.url)),
});

after(() => server.close());

export function test(name: string, run: (mokksy: MokksyClient, context: TestContext) => Promise<void>): void {
  nodeTest(name, async (context) => {
    const scope = server.scope();
    try {
      await run(scope, context);
    } finally {
      context.after(async () => {
        try {
          await scope.verifyNoUnexpectedRequests();
        } finally {
          await scope.reset();
        }
      });
    }
  });
}
