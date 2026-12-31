// snips-start: ts_home_failure_simulation
import { Mokksy } from "@mokksy/mokksy";

const mokksy = await Mokksy.start();

await mokksy.register({
  method: "POST",
  path: "/payments",
  reply: {
    kind: "raw", status: 429,
    headers: { "Retry-After": "30" },
    body: { error: "rate_limited" },
  },
});

const response = await fetch(`${mokksy.baseUrl}/payments`, {
  method: "POST",
});
console.log(response.status, response.headers.get("retry-after")); // 429 30
await mokksy.close();
// snips-end: ts_home_failure_simulation
