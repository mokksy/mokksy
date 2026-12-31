import json
from collections.abc import Mapping
from typing import Any

from mokksy._journal import RecordedRequest
from mokksy._json import JsonValue
from mokksy._stub import RegisteredStub


class FakeAdmin:
    """A `StubAdmin` that records the registered stub payloads instead of sending them."""

    def __init__(self) -> None:
        self.registered: list[Mapping[str, JsonValue] | str] = []

    def register(self, stub: Mapping[str, JsonValue] | str) -> RegisteredStub:
        self.registered.append(stub)
        return RegisteredStub(self, "fake")

    def requests(self, stub_id: str | None = None) -> list[RecordedRequest]:
        return []

    def unmatched_requests(self, closest_stub_id: str | None = None) -> list[RecordedRequest]:
        return []

    def unmatched_with_note(
        self, closest_stub_id: str | None = None, timeout: float | None = None
    ) -> tuple[list[RecordedRequest], str]:
        return [], ""

    def match_count(self, stub_id: str, timeout: float | None = None) -> int:
        return 0

    def remove_stub(self, id: str) -> bool:
        return True


def payloads(admin: FakeAdmin) -> list[Any]:
    """The registered payloads as plain JSON, for indexing in assertions."""
    return json.loads(json.dumps(admin.registered))
