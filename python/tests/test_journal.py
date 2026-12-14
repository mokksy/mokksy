from typing import Any

import pytest

from mokksy import RecordedRequest

BODY = {"a": [{"b": 1}], "arr": [1, 2], "k/e~y": "v", "": "empty-key"}


def request(body: Any = BODY, **extra: Any) -> RecordedRequest:
    wire: dict[str, Any] = {"method": "POST", "path": "/p", "headers": {}, "receivedAtMs": 1, "body": body}
    wire.update(extra)
    return RecordedRequest.from_wire(wire)


def test_whole_body_for_missing_or_empty_pointer() -> None:
    # [PY-30, CLIENT-35]
    r = request()
    assert r.body() == BODY
    assert r.body("") == BODY


@pytest.mark.parametrize(
    ("pointer", "expected"),
    [("/a/0/b", 1), ("/arr/1", 2), ("/k~1e~0y", "v"), ("/", "empty-key"), ("/a/0", {"b": 1})],
)
def test_pointer_resolves(pointer: str, expected: object) -> None:
    # [PY-30, CLIENT-35]
    assert request().body(pointer) == expected


@pytest.mark.parametrize("pointer", ["/a~2", "/arr/01", "/arr/-", "/arr/2", "/missing", "/a/0/b/c", "/arr/x"])
def test_missing_or_invalid_pointer_is_none(pointer: str) -> None:
    # [PY-30, CLIENT-35]
    assert request().body(pointer) is None


def test_pointer_without_leading_slash_is_rejected() -> None:
    # [PY-30]
    with pytest.raises(ValueError):
        request().body("a")


def test_wire_fields_are_typed() -> None:
    # [PY-30, CLIENT-35]
    r = request(
        query="x=1",
        scope="s",
        matchedStub="m",
        closestStub={"id": "c", "name": None, "failed": ["header x"]},
    )
    assert (r.method, r.path, r.query, r.scope, r.matched_stub, r.received_at_ms) == ("POST", "/p", "x=1", "s", "m", 1)
    assert r.closest_stub is not None
    assert (r.closest_stub.id, r.closest_stub.failed) == ("c", ["header x"])
    assert request().closest_stub is None
