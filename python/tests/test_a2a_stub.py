import uuid

import httpx
import pytest
from raw_http import post, rpc

from mokksy import JsonValue, MokksyClient


def test_a2a_result_echoes_id_unless_pinned(mokksy: MokksyClient) -> None:
    # [PY-40, CLIENT-20]
    echo, pinned = f"/a2a-{uuid.uuid4()}", f"/a2a-{uuid.uuid4()}"
    mokksy.a2a(echo).method("SendMessage").reply_result({"ok": True})
    mokksy.a2a(pinned).method("SendMessage").response_id("fixed").reply_result({"ok": True})
    assert post(mokksy, echo, rpc("SendMessage", "abc")).json()["id"] == "abc"
    assert post(mokksy, pinned, rpc("SendMessage", "abc")).json()["id"] == "fixed"


@pytest.mark.parametrize("prefix", ["", "/agents/one"])
def test_agent_card(mokksy: MokksyClient, prefix: str) -> None:
    # [CLIENT-25, PY-40, CLIENT-20]
    prefix = f"{prefix}/{uuid.uuid4()}" if prefix else prefix
    card: dict[str, JsonValue] = {"name": "Agent", "skills": [{"id": "s", "tags": None}]}
    stub = mokksy.agent_card(card, prefix=prefix)
    r = httpx.get(f"{mokksy.base_url}{prefix}/.well-known/agent-card.json")
    assert r.status_code == 200 and r.json() == card
    stub.verify(times=1)


def test_agent_card_negative_delay_raises_value_error(mokksy: MokksyClient) -> None:
    # [PY-43]
    with pytest.raises(ValueError):
        mokksy.agent_card({"name": "Agent"}, delay=-1)
