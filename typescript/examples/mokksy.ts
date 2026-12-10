// One server per test file, shared by its tests.
import { after } from "node:test";
import { MokksyClient, MokksyServer } from "@mokksy/mokksy";

const binary = process.env.MOKKSY_BIN ?? new URL("../../rust/target/debug/mokksy", import.meta.url).pathname;
const server = await MokksyServer.start(binary);
export const mokksy = new MokksyClient(server.baseUrl);

after(async () => {
  try {
    await mokksy.verifyNoUnexpectedRequests();
  } finally {
    server.close();
  }
});
