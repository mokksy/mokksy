// [CLIENT-40, SRV-47]
// snips-start: blog_delivery_quote
import assert from "node:assert/strict";
import { test } from "node:test";
import { Mokksy } from "@mokksy/mokksy";

async function quoteDelivery(baseUrl: string, postalCode: string, weightGrams: number) {
  const response = await fetch(`${baseUrl}/v1/rates`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ destination: { postal_code: postalCode }, weight_grams: weightGrams }),
  });
  if (!response.ok) throw new Error(`Carrier returned HTTP ${response.status}`);
  const rate = await response.json();
  return { service: rate.service, priceCents: rate.amount_minor, currency: rate.currency };
}
// snips-end: blog_delivery_quote

// snips-start: blog_delivery_quote_test
test("quotes standard delivery for the requested parcel", async () => {
  const mokksy = await Mokksy.start();
  try {
    const carrier = await mokksy.post("/v1/rates")
      .replyJson({ service: "standard", amount_minor: 695, currency: "EUR" });

    assert.deepEqual(await quoteDelivery(mokksy.baseUrl, "10111", 750), {
      service: "standard", priceCents: 695, currency: "EUR",
    });
    await carrier.verify(1);
    await mokksy.verifyNoUnexpectedRequests();
    const [request] = await carrier.requests();
    assert.deepEqual(request.body(), { destination: { postal_code: "10111" }, weight_grams: 750 });
  } finally {
    await mokksy.close();
  }
});
// snips-end: blog_delivery_quote_test
