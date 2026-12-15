"""Raw-HTTP helpers for the provider stub tests: behavior no SDK exposes (see `examples/` for the SDK tests)."""

import uuid
from typing import Any

import httpx

from mokksy import MokksyClient


def post(mokksy: MokksyClient, path: str, body: dict[str, Any]) -> httpx.Response:
    return httpx.post(f"{mokksy.base_url}{path}", json=body, timeout=10)


def unique(prefix: str) -> str:
    return f"{prefix}-{uuid.uuid4()}"


def chat_body(model: str, **extra: Any) -> dict[str, Any]:
    return {"model": model, "messages": [{"role": "user", "content": "hi"}], **extra}


def sse_data(response: httpx.Response) -> str:
    return "\n".join(line for line in response.text.splitlines() if line.startswith("data:"))


def rpc(method: str, id: str | int, **params: Any) -> dict[str, Any]:
    return {"jsonrpc": "2.0", "id": id, "method": method, "params": params}
