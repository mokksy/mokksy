import uuid
from typing import Any

import httpx
import pytest
from raw_http import post, rpc

from mokksy import JsonValue, MokksyScope


def test_a2a_result_echoes_id_unless_pinned(mokksy: MokksyScope) -> None:
    # [PY-40, CLIENT-20]
    echo, pinned = f"/a2a-{uuid.uuid4()}", f"/a2a-{uuid.uuid4()}"
    mokksy.a2a(echo).method("SendMessage").reply_result({"ok": True})
    mokksy.a2a(pinned).method("SendMessage").reply_result({"ok": True}, response_id="fixed")
    assert post(mokksy, echo, rpc("SendMessage", "abc")).json()["id"] == "abc"
    assert post(mokksy, pinned, rpc("SendMessage", "abc")).json()["id"] == "fixed"


@pytest.mark.parametrize("prefix", ["", "/agents/one"])
def test_agent_card(mokksy: MokksyScope, prefix: str) -> None:
    # [CLIENT-25, PY-40, CLIENT-20, CLIENT-124]
    prefix = f"{prefix}/{uuid.uuid4()}" if prefix else prefix
    card: dict[str, JsonValue] = {"name": "Agent", "skills": [{"id": "s", "tags": None}]}
    stub = mokksy.agent_card(card, prefix=prefix)
    r = httpx.get(f"{mokksy.base_url}{prefix}/.well-known/agent-card.json")
    assert r.status_code == 200 and r.json() == card
    stub.verify(times=1)


def test_agent_card_negative_delay_raises_value_error(mokksy: MokksyScope) -> None:
    # [PY-43, CLIENT-124]
    with pytest.raises(ValueError):
        mokksy.agent_card({"name": "Agent"}, delay=-1)


@pytest.mark.parametrize(
    "card", ['{"name":"a"}', [], [("name", "a")], 5, None, {"x": float("nan")}, {"x": float("inf")}]
)
def test_agent_card_rejects_what_is_not_a_json_object(mokksy: MokksyScope, card: Any) -> None:
    # [CLIENT-124]
    with pytest.raises(ValueError):
        mokksy.agent_card(card)
    assert mokksy.stubs() == []
