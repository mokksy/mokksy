# [CLIENT-40, SRV-47]
# snips-start: first_integration_python
import httpx
from mokksy import MokksyClient


def check_risk(base_url: str, customer_id: int, amount: int) -> httpx.Response:
    return httpx.post(
        f"{base_url}/risk/check",
        json={"customerId": customer_id, "amount": amount},
    )


def test_risk_check(mokksy: MokksyClient) -> None:
    stub = (
        mokksy.stub("POST", "/risk/check")
        .match_equals("/customerId", 123)
        .match_equals("/amount", 2500)
        .reply_json({"decision": "review"}, status=202)
    )

    response = check_risk(mokksy.base_url, customer_id=123, amount=2500)

    assert response.status_code == 202
    assert response.json() == {"decision": "review"}
    stub.verify(times=1)
    mokksy.verify_no_unexpected_requests()
# snips-end: first_integration_python
