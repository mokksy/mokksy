# [CLIENT-23, SRV-73]
# snips-start: blog_failures
import json
from typing import cast

import httpx
from mokksy import MokksyScope, RegisteredStub


def unavailable(reason: str) -> dict[str, object]:
    return {"can_confirm": False, "reason": reason}


def checkout_quote(base_url: str) -> dict[str, object]:
    try:
        response = httpx.get(f"{base_url}/quote", timeout=1)
        if response.is_error:
            return unavailable("carrier-status")
        quote = response.json()
        price = cast("dict[str, object]", quote).get("priceCents") if isinstance(quote, dict) else None
    except httpx.TimeoutException:
        return unavailable("carrier-timeout")
    except json.JSONDecodeError:
        return unavailable("invalid-quote")
    if type(price) is not int or price < 0:  # bool is an int subclass
        return unavailable("invalid-quote")
    return {"can_confirm": True, "price_cents": price}
# snips-end: blog_failures


# snips-start: blog_failures_test
def check(mokksy: MokksyScope, carrier: RegisteredStub, reason: str) -> None:
    assert checkout_quote(mokksy.base_url) == unavailable(reason)
    carrier.verify(times=1)


def test_carrier_timeout(mokksy: MokksyScope) -> None:
    carrier = mokksy.get("/quote").reply_json({"priceCents": 695}, delay=5)
    check(mokksy, carrier, "carrier-timeout")


def test_carrier_status(mokksy: MokksyScope) -> None:
    carrier = mokksy.get("/quote").reply_error(503, json={"error": "temporarily unavailable"})
    check(mokksy, carrier, "carrier-status")


def test_invalid_quote(mokksy: MokksyScope) -> None:
    carrier = mokksy.get("/quote").reply(body='{"priceCents":')
    check(mokksy, carrier, "invalid-quote")
# snips-end: blog_failures_test
