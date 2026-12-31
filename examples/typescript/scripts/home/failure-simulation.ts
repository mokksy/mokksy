// snips-start: ts_home_failure_simulation
import { MokksyClient, MokksyServer } from "@mokksy/mokksy";

const server = await MokksyServer.start();
const mokksy = new MokksyClient(server.baseUrl);

await mokksy.register({
  method: "POST",
  path: "/payments",
  respond: {
    kind: "raw", status: 429,
    headers: { "Retry-After": "30" },
    body: { error: "rate_limited" },
  },
});

const response = await fetch(`${mokksy.baseUrl}/payments`, {
  method: "POST",
});
console.log(response.status, response.headers.get("retry-after")); // 429 30
await server.close();
// snips-end: ts_home_failure_simulation
