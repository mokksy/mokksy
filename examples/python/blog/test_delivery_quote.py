# [CLIENT-40, SRV-47]
# snips-start: blog_delivery_quote
import httpx
from mokksy import MokksyScope


def quote_delivery(base_url: str, postal_code: str, weight_grams: int) -> dict[str, object]:
    response = httpx.post(
        f"{base_url}/v1/rates",
        json={"destination": {"postal_code": postal_code}, "weight_grams": weight_grams},
    )
    response.raise_for_status()
    rate = response.json()
    return {"service": rate["service"], "price_cents": rate["amount_minor"], "currency": rate["currency"]}
# snips-end: blog_delivery_quote


# snips-start: blog_delivery_quote_test
def test_quotes_standard_delivery(mokksy: MokksyScope) -> None:
    carrier = mokksy.post("/v1/rates").reply_json({"service": "standard", "amount_minor": 695, "currency": "EUR"})

    quote = quote_delivery(mokksy.base_url, "10111", 750)

    assert quote == {"service": "standard", "price_cents": 695, "currency": "EUR"}
    carrier.verify(times=1)
    mokksy.verify_no_unexpected_requests()
    [request] = carrier.requests()
    assert request.body() == {"destination": {"postal_code": "10111"}, "weight_grams": 750}
# snips-end: blog_delivery_quote_test
