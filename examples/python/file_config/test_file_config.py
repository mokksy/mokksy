"""The YAML files shown in the docs, loaded by the server itself."""

from pathlib import Path

import httpx
import pytest
from mokksy import MokksyServer

CONFIG = Path(__file__).parents[2] / "config"


# [SRV-10]
def test_minimal_config(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("MOKKSY_CONFIG", str(CONFIG / "minimal.yaml"))
    with MokksyServer.start() as mokksy:
        assert httpx.get(f"{mokksy.base_url}/ping").json() == {"response": "Pong"}


# [SRV-10, SRV-46]
def test_orders_config(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("MOKKSY_CONFIG", str(CONFIG / "orders.yaml"))
    with MokksyServer.start() as mokksy:
        response = httpx.post(
            f"{mokksy.base_url}/orders",
            headers={"Authorization": "Bearer token123"},
            content='{"userId":"42","product":"widget"}',
        )

        assert response.status_code == 201
        assert response.headers["Location"] == "/orders/abc-123"
        assert response.json() == {"orderId": "abc-123"}


# [SRV-10, SRV-75]
def test_streams_config(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("MOKKSY_CONFIG", str(CONFIG / "streams.yaml"))
    with MokksyServer.start() as mokksy:
        updates = httpx.post(f"{mokksy.base_url}/orders/stream").text
        assert all(status in updates for status in ("processing", "shipped", "delivered"))
        assert httpx.get(f"{mokksy.base_url}/feed").text == "chunk-one\nchunk-two\n"
