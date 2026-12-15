import json
import time
import uuid
from collections.abc import Mapping
from types import MappingProxyType
from typing import Any

import httpx
import pytest

from mokksy import JsonValue, Method, MokksyClient, MokksyError

METHODS: list[Method] = ["GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS"]


def call(mokksy: MokksyClient, method: Method, path: str, **kwargs: Any) -> httpx.Response:
    return httpx.request(method, f"{mokksy.base_url}{path}", **kwargs)


@pytest.mark.parametrize("method", METHODS)
def test_reply_text(mokksy: MokksyClient, method: Method) -> None:
    # [CLIENT-26, PY-42]
    mokksy.stub(method, "/t").reply_text("ok")
    r = call(mokksy, method, "/t")
    assert r.status_code == 200
    assert r.headers["content-type"].startswith("text/plain")
    assert r.text == ("" if method == "HEAD" else "ok")


@pytest.mark.parametrize("method", METHODS)
def test_reply_status_is_empty(mokksy: MokksyClient, method: Method) -> None:
    # [CLIENT-26, PY-42]
    mokksy.stub(method, "/s").reply_status(204)
    r = call(mokksy, method, "/s")
    assert r.status_code == 204
    assert r.content == b""


@pytest.mark.parametrize("method", METHODS)
def test_reply_text_with_status_content_type_and_headers(mokksy: MokksyClient, method: Method) -> None:
    # [CLIENT-26, SRV-72, PY-42]
    mokksy.stub(method, "/c").reply_text(
        "created", status=201, content_type="text/csv", headers={"Location": "/items/42"}
    )
    r = call(mokksy, method, "/c")
    assert (r.status_code, r.headers["location"], r.headers["content-type"]) == (201, "/items/42", "text/csv")
    if method != "HEAD":
        assert r.text == "created"


@pytest.mark.parametrize("method", METHODS)
def test_reply_json(mokksy: MokksyClient, method: Method) -> None:
    # [PY-41]
    mokksy.stub(method, "/j").reply_json({"a": 1}, headers={"x-id": "7"})
    r = call(mokksy, method, "/j")
    assert r.headers["content-type"].startswith("application/json")
    assert r.headers["x-id"] == "7"
    if method != "HEAD":
        assert r.json() == {"a": 1}


@pytest.mark.parametrize("status", [99, 204, 205, 304, 600])
def test_body_replies_reject_statuses_without_content(mokksy: MokksyClient, status: int) -> None:
    # [CLIENT-26, PY-42]
    stub = mokksy.stub("GET", "/bad")
    with pytest.raises(ValueError):
        stub.reply_text("x", status=status)
    with pytest.raises(ValueError):
        stub.reply_json({}, status=status)
    assert mokksy.requests() == []


@pytest.mark.parametrize("status", [199, 600])
def test_reply_status_range(mokksy: MokksyClient, status: int) -> None:
    # [CLIENT-26, PY-42]
    with pytest.raises(ValueError):
        mokksy.stub("GET", "/bad").reply_status(status)


def test_header_and_body_contains_matchers(mokksy: MokksyClient) -> None:
    # [CLIENT-21]
    mokksy.stub("POST", "/m").header("x-token", "abc").body_contains("needle").reply_text("matched")
    assert call(mokksy, "POST", "/m", content="has needle", headers={"x-token": "abc"}).text == "matched"
    assert call(mokksy, "POST", "/m", content="has needle").status_code == 404
    assert call(mokksy, "POST", "/m", content="hay", headers={"x-token": "abc"}).status_code == 404


def test_body_matchers(mokksy: MokksyClient) -> None:
    # [CLIENT-21, PY-41]
    (
        mokksy.stub("POST", "/b")
        .match_equals("/name", "x")
        .match_contains("/text", "ell")
        .match_near("/n", 0.7)
        .reply_text("hit")
    )
    hit = {"name": "x", "text": "hello", "n": 0.699999988}
    assert call(mokksy, "POST", "/b", json=hit).text == "hit"
    assert call(mokksy, "POST", "/b", json=hit | {"name": "y"}).status_code == 404
    assert call(mokksy, "POST", "/b", json=hit | {"text": "xyz"}).status_code == 404
    assert call(mokksy, "POST", "/b", json=hit | {"n": 0.8}).status_code == 404


def test_match_near_epsilon(mokksy: MokksyClient) -> None:
    # [CLIENT-21]
    mokksy.stub("POST", "/e").match_near("/n", 1.0, epsilon=0.1).reply_text("hit")
    assert call(mokksy, "POST", "/e", json={"n": 1.05}).text == "hit"
    assert call(mokksy, "POST", "/e", json={"n": 1.5}).status_code == 404


@pytest.mark.parametrize("value", [{"k": [1, None]}, [1, "x", None], "plain", 1.5, True, 0])
def test_match_equals_takes_native_json_values(mokksy: MokksyClient, value: JsonValue) -> None:
    # [PY-41]
    path = f"/eq-{uuid.uuid4()}"
    stub = mokksy.stub("POST", path).match_equals("/v", value).reply_text("hit")
    assert call(mokksy, "POST", path, json={"v": value}).text == "hit"
    assert call(mokksy, "POST", path, json={"v": json.dumps(value)}).status_code == 404  # not sent JSON-encoded
    stub.verify(times=1)


def test_match_equals_rejects_json_null(mokksy: MokksyClient) -> None:
    # [PY-41]
    with pytest.raises(ValueError, match="null"):
        mokksy.stub("POST", "/x").match_equals("/v", None)


def test_once_serves_one_request_then_404_is_journaled(mokksy: MokksyClient) -> None:
    # [CLIENT-21]
    stub = mokksy.stub("GET", "/once").once().reply_text("first")
    assert call(mokksy, "GET", "/once").text == "first"
    assert call(mokksy, "GET", "/once").status_code == 404
    assert [r.path for r in mokksy.unmatched_requests()] == ["/once"]
    assert stub.match_count() == 1
    stub.verify(1)


def test_delay(mokksy: MokksyClient) -> None:
    # [CLIENT-21, PY-43]
    mokksy.stub("GET", "/slow").delay(0.3).reply_text("late")
    started = time.monotonic()
    assert call(mokksy, "GET", "/slow").text == "late"
    assert time.monotonic() - started >= 0.25


def test_reply_error(mokksy: MokksyClient) -> None:
    # [CLIENT-23]
    mokksy.stub("GET", "/err").reply_error(503, '{"e":1}')
    r = call(mokksy, "GET", "/err")
    assert (r.status_code, r.json()) == (503, {"e": 1})
    assert r.headers["content-type"].startswith("application/json")


def test_agent_card_and_register_accept_read_only_mappings(mokksy: MokksyClient) -> None:
    # [PY-41]
    prefix = f"/{uuid.uuid4()}"
    mokksy.agent_card(MappingProxyType({"name": "Agent"}), prefix=prefix)
    assert httpx.get(f"{mokksy.base_url}{prefix}/.well-known/agent-card.json").json() == {"name": "Agent"}

    path = f"/ro-{uuid.uuid4()}"
    read_only: Mapping[str, JsonValue] = MappingProxyType(
        {"method": "GET", "path": path, "respond": {"kind": "raw", "body": "ro"}}
    )
    stub = mokksy.register(read_only)
    assert httpx.get(f"{mokksy.base_url}{path}").text == "ro"
    stub.verify(times=1)


@pytest.mark.parametrize("value", [float("nan"), float("inf"), float("-inf")])
def test_non_finite_floats_raise_value_error_before_any_admin_request(mokksy: MokksyClient, value: float) -> None:
    # [PY-43]
    with pytest.raises(ValueError):
        mokksy.stream_command("any-id", "chunk", value)
    with pytest.raises(ValueError):
        mokksy.agent_card({"name": "Agent", "score": value})
    with pytest.raises(ValueError):
        mokksy.register({"method": "GET", "path": "/nan", "respond": {"kind": "raw", "body": "x", "n": value}})
    with pytest.raises(ValueError):
        mokksy.stub("GET", "/nan").reply_json({"n": value})


def test_register_sends_a_string_stub_verbatim(mokksy: MokksyClient) -> None:
    # [PY-43]
    with pytest.raises(MokksyError, match="Stub rejected: 400"):
        mokksy.register('{"method": "GET", "path": "/nan", "n": NaN}')
