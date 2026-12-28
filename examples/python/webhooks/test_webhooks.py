import httpx
from mokksy import EventQuery, MokksyClient


def ship_order(webhook_url: str) -> httpx.Response:
    """Stands in for the code under test, which notifies a subscriber."""
    order = {"event": "order.shipped", "orderId": "42"}
    return httpx.post(webhook_url, json=order, headers={"X-Signature": "sha256=abc"})


def ship_order_with_retry(webhook_url: str) -> None:
    """Stands in for the code under test, which retries once."""
    if ship_order(webhook_url).is_error:
        ship_order(webhook_url)


# [CLIENT-80]
def test_receive(mokksy: MokksyClient) -> None:
    # snips-start: webhooks_receive
    mokksy.stub("POST", "/hooks/orders").reply_status(204)

    ship_order(f"{mokksy.base_url}/hooks/orders")  # your code

    webhook = mokksy.await_event(
        EventQuery.request("/hooks/orders").match_equals("/event", "order.shipped")
    )
    assert webhook.request.headers["x-signature"] == "sha256=abc"
    # snips-end: webhooks_receive


# [CLIENT-80, CLIENT-81, SRV-61]
def test_retry(mokksy: MokksyClient) -> None:
    # snips-start: webhooks_retry
    mokksy.stub("POST", "/hooks/orders").once().reply_status(503)
    accepted = mokksy.stub("POST", "/hooks/orders").reply_status(204)

    ship_order_with_retry(f"{mokksy.base_url}/hooks/orders")  # your code

    accepted.await_requests(1)
    mokksy.verify_events(EventQuery.request("/hooks/orders"), times=2)
    # snips-end: webhooks_retry


# [SRV-163, SRV-164, SRV-169]
def test_send(mokksy: MokksyClient) -> None:
    mokksy.stub("POST", "/app/payment-hook").reply_status(204)
    app_url = f"{mokksy.base_url}/app"
    # snips-start: webhooks_send
    mokksy.register({
        "method": "POST",
        "path": "/payments",
        "respond": {"kind": "raw", "status": 202, "body": {"id": "pay_1", "status": "pending"}},
        "then": [{
            "action": "webhook",
            "url": f"{app_url}/payment-hook",  # an endpoint of your application
            "headers": {"x-signature": "sha256=abc"},
            "data": {"id": "pay_1", "status": "paid"},
            "delayMs": 200,
        }],
    })

    httpx.post(f"{mokksy.base_url}/payments")  # your code calls the provider

    # Your application has answered the webhook; now check what it did
    mokksy.await_event(EventQuery.any().where(lambda event: event.type == "webhookReply"))
    # snips-end: webhooks_send
    received = mokksy.await_event(EventQuery.request("/app/payment-hook"))
    assert received.request.body() == {"id": "pay_1", "status": "paid"}
