// snips-start: ts_home_simple_post
import { MokksyClient, MokksyServer } from "@mokksy/mokksy";

const server = await MokksyServer.start();
const mokksy = new MokksyClient(server.baseUrl);

await mokksy.register({
  method: "POST",
  path: "/items",
  bodyContains: ["widget"],
  respond: {
    kind: "raw", status: 201, body: { id: "42" },
    headers: { Location: "/items/42" },
  },
});

const response = await fetch(`${mokksy.baseUrl}/items`, {
  method: "POST",
  headers: { "content-type": "application/json" },
  body: JSON.stringify({ name: "widget" }),
});
console.log(await response.json()); // { id: "42" }
await server.close();
// snips-end: ts_home_simple_post
