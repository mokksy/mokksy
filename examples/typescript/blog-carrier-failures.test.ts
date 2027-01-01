// [CLIENT-23, SRV-73]
// snips-start: blog_failures
import assert from "node:assert/strict";
import { test } from "node:test";
import { Mokksy, type HttpStub } from "@mokksy/mokksy";

async function checkoutQuote(baseUrl: string) {
  const signal = AbortSignal.timeout(1_000);
  const unavailable = (reason: string) => ({ canConfirm: false, reason });
  try {
    const response = await fetch(`${baseUrl}/quote`, { signal });
    if (!response.ok) return unavailable("carrier-status");
    const quote = await response.json();
    if (!Number.isInteger(quote?.priceCents) || quote.priceCents < 0) {
      return unavailable("invalid-quote");
    }
    return { canConfirm: true, priceCents: quote.priceCents };
  } catch (error) {
    if (signal.aborted) return unavailable("carrier-timeout");
    if (error instanceof SyntaxError) return unavailable("invalid-quote");
    throw error;
  }
}
// snips-end: blog_failures

// snips-start: blog_failures_test
const cases = [
  ["carrier-timeout", (stub: HttpStub) => stub.replyJson({ priceCents: 695 }, { delayMs: 5_000 })],
  ["carrier-status", (stub: HttpStub) => stub.replyError(503, { json: { error: "temporarily unavailable" } })],
  ["invalid-quote", (stub: HttpStub) => stub.reply({ body: '{"priceCents":' })],
] as const;

for (const [reason, script] of cases) {
  test(reason, async () => {
    const mokksy = await Mokksy.start();
    try {
      const carrier = await script(mokksy.get("/quote"));

      assert.deepEqual(await checkoutQuote(mokksy.baseUrl), { canConfirm: false, reason });
      await carrier.verify(1);
    } finally {
      await mokksy.close();
    }
  });
}
// snips-end: blog_failures_test
