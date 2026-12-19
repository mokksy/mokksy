import httpx
from mokksy import MokksyClient


# [SRV-42, SRV-73]
# snips-start: stubbing_get
def test_get(mokksy: MokksyClient) -> None:
    mokksy.stub("GET", "/ping").header("Foo", "bar").reply_json({"response": "Pong"})

    response = httpx.get(f"{mokksy.base_url}/ping", headers={"Foo": "bar"})

    assert response.status_code == 200
    assert response.json() == {"response": "Pong"}
# snips-end: stubbing_get


# [SRV-63]
# snips-start: stubbing_not_found
def test_not_found(mokksy: MokksyClient) -> None:
    mokksy.stub("GET", "/ping").header("Foo", "bar").reply_text("Pong")

    response = httpx.get(f"{mokksy.base_url}/ping", headers={"Foo": "baz"})

    assert response.status_code == 404
# snips-end: stubbing_not_found


# [SRV-46, SRV-72]
# snips-start: stubbing_post
def test_post(mokksy: MokksyClient) -> None:
    mokksy.stub("POST", "/things").body_contains('"42"').reply_json(
        {"id": "42", "name": "thing-42"}, status=201, headers={"Location": "/things/42"},
    )

    response = httpx.post(f"{mokksy.base_url}/things", json={"id": "42"})

    assert response.status_code == 201
    assert response.headers["Location"] == "/things/42"
    assert response.json() == {"id": "42", "name": "thing-42"}
# snips-end: stubbing_post


# [SRV-47, SRV-49]
# snips-start: stubbing_body
def test_match_body(mokksy: MokksyClient) -> None:
    mokksy.stub("POST", "/items").match_equals("/name", "widget").match_equals("/quantity", 3).reply_text("accepted")

    response = httpx.post(f"{mokksy.base_url}/items", json={"name": "widget", "quantity": 3})

    assert response.text == "accepted"
# snips-end: stubbing_body


# [SRV-73]
# snips-start: stubbing_status
def test_status_only(mokksy: MokksyClient) -> None:
    mokksy.stub("DELETE", "/accounts/42").reply_status(204)

    response = httpx.delete(f"{mokksy.base_url}/accounts/42")

    assert response.status_code == 204
# snips-end: stubbing_status


# [SRV-61]
# snips-start: stubbing_once
def test_once(mokksy: MokksyClient) -> None:
    mokksy.stub("GET", "/token").once().reply_text("test-token")

    assert httpx.get(f"{mokksy.base_url}/token").status_code == 200
    assert httpx.get(f"{mokksy.base_url}/token").status_code == 404
# snips-end: stubbing_once
