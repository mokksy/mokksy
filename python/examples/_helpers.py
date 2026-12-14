"""Helpers shared by the SDK conformance tests."""

import asyncio
from collections.abc import Awaitable, Callable
from uuid import uuid4

SDK_TIMEOUT = 2.0
"""Seconds an SDK waits for a reply that is expected to arrive promptly."""

SLOW_REPLY = 1.5
"""Seconds a stub delays a reply meant to outlast `SHORT_TIMEOUT`."""

SHORT_TIMEOUT = 0.5
"""Seconds an SDK waits when the reply is expected to time out."""

SCENARIO_TIMEOUT = 5.0
"""Seconds one whole async scenario may take."""


def new_model(prefix: str) -> str:
    """A model name unique to one test, so stubs of parallel tests never overlap."""
    return f"{prefix}-{uuid4().hex[:8]}"


def run_bounded[T](scenario: Callable[[], Awaitable[T]], timeout: float = SCENARIO_TIMEOUT) -> T:
    """Runs an SDK's async client from a synchronous test, with a hard bound on the whole scenario."""

    async def bounded() -> T:
        return await asyncio.wait_for(scenario(), timeout)

    return asyncio.run(bounded())
