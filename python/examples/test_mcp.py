from collections.abc import Awaitable, Callable
from typing import Any
from uuid import uuid4

import pytest
from _helpers import SHORT_TIMEOUT, SLOW_REPLY, run_bounded
from mcp import Client
from mcp.shared.exceptions import MCPError
from mcp_types import INTERNAL_ERROR, INVALID_PARAMS, REQUEST_TIMEOUT

from mokksy import JsonValue, McpStub, MokksyScope

SERVER_INFO: dict[str, JsonValue] = {"name": "mokksy", "version": "1.2.3"}
CAPABILITIES: dict[str, JsonValue] = {"tools": {}, "resources": {}, "prompts": {}}
TEXT_FILE: dict[str, JsonValue] = {"uri": "file:///a.txt", "mimeType": "text/plain", "text": "hello"}


class McpServer:
    """A mock MCP endpoint on its own path, with the handshake stubbed so any SDK call can follow."""

    def __init__(self, mokksy: MokksyScope) -> None:
        self.mokksy = mokksy
        self.path = f"/mcp-{uuid4().hex}"
        self.mcp("initialize").reply_result(
            {"protocolVersion": "2025-06-18", "capabilities": CAPABILITIES, "serverInfo": SERVER_INFO}
        )
        # a notification has no id: acknowledge with 202 Accepted
        self.accept("notifications/initialized")
        # the SDK may open a GET SSE stream; 405 = none
        mokksy.register({"method": "GET", "path": self.path, "reply": {"kind": "raw", "status": 405}})

    def mcp(self, method: str) -> McpStub:
        return self.mokksy.mcp(self.path).method(method)

    def accept(self, notification: str) -> None:
        self.mokksy.post(self.path).body("/method", notification).reply_status(202)

    def list_tools(self, *names: str) -> None:
        # on a tool result the SDK lists the tools to find the output schema it validates structured content against
        tools: list[JsonValue] = [{"name": n, "inputSchema": {"type": "object"}} for n in names]
        self.mcp("tools/list").reply_result({"tools": tools})

    def session[T](self, scenario: Callable[[Client], Awaitable[T]], read_timeout: float | None = None) -> T:
        async def connected() -> T:
            failure: Exception
            async with Client(
                f"{self.mokksy.base_url}{self.path}", mode="legacy", read_timeout_seconds=read_timeout
            ) as client:
                try:
                    return await scenario(client)
                except Exception as e:  # noqa: BLE001 -- leaving the client's task group would wrap it in an ExceptionGroup
                    failure = e
            raise failure

        return run_bounded(connected)


@pytest.fixture
def server(mokksy: MokksyScope) -> McpServer:
    return McpServer(mokksy)


def test_handshake_reports_the_stubbed_server_info_and_capabilities(server: McpServer) -> None:
    # [PY-70, SRV-88, CLIENT-20]
    async def info(client: Client) -> tuple[Any, Any]:
        return client.server_info, client.server_capabilities

    server_info, capabilities = server.session(info)

    assert server_info is not None
    assert (server_info.name, server_info.version) == ("mokksy", "1.2.3")
    assert capabilities.model_dump(exclude_none=True) == CAPABILITIES


def test_structured_tool_output_is_validated_against_its_output_schema(server: McpServer) -> None:
    # [PY-70, SRV-88, CLIENT-20]
    output_schema: dict[str, JsonValue] = {
        "type": "object",
        "properties": {"temp": {"type": "number"}},
        "required": ["temp"],
    }
    input_schema: dict[str, JsonValue] = {"type": "object"}
    server.mcp("tools/list").reply_result(
        {
            "tools": [
                {"name": "good", "inputSchema": input_schema, "outputSchema": output_schema},
                {"name": "bad", "inputSchema": input_schema, "outputSchema": output_schema},
            ]
        }
    )
    good_call = (
        server.mcp("tools/call").tool_name("good").reply_result({"content": [], "structuredContent": {"temp": 21}})
    )
    bad_call = (
        server.mcp("tools/call").tool_name("bad").reply_result({"content": [], "structuredContent": {"temp": "warm"}})
    )

    async def scenario(client: Client) -> tuple[Any, Any]:
        tools = await client.list_tools()
        good = await client.call_tool("good")
        with pytest.raises(RuntimeError) as bad:
            await client.call_tool("bad")
        return tools, (good, bad.value)

    tools, (good, bad) = server.session(scenario)

    assert tools.tools[0].output_schema == output_schema
    assert good.structured_content == {"temp": 21}
    assert "'warm' is not of type 'number'" in str(bad)
    good_call.verify(times=1)
    bad_call.verify(times=1)


def test_calls_a_tool_by_name(server: McpServer) -> None:
    # [PY-70, SRV-88, CLIENT-20]
    server.list_tools("weather")
    stub = server.mcp("tools/call").tool_name("weather").reply_tool_text("Sunny")

    result = server.session(lambda client: client.call_tool("weather", {}))

    assert [c.model_dump(exclude_none=True) for c in result.content] == [{"type": "text", "text": "Sunny"}]
    assert not result.is_error
    stub.verify(times=1)


def test_a_tool_error_result_is_returned_not_raised(server: McpServer) -> None:
    # [PY-70, SRV-88, CLIENT-20]
    stub = (
        server.mcp("tools/call")
        .tool_name("flaky")
        .reply_result({"content": [{"type": "text", "text": "boom"}], "isError": True})
    )

    result = server.session(lambda client: client.call_tool("flaky", {}))

    assert result.is_error
    assert [c.model_dump(exclude_none=True) for c in result.content] == [{"type": "text", "text": "boom"}]
    stub.verify(times=1)


def test_lists_and_reads_resources_by_uri(server: McpServer) -> None:
    # [PY-70, SRV-88, CLIENT-20]
    list_stub = server.mcp("resources/list").reply_result({"resources": [{"uri": "file:///a.txt", "name": "a"}]})
    read_stub = server.mcp("resources/read").resource_uri("file:///a.txt").reply_result({"contents": [TEXT_FILE]})

    async def scenario(client: Client) -> tuple[Any, Any]:
        return await client.list_resources(), await client.read_resource("file:///a.txt")

    listed, read = server.session(scenario)

    assert [(r.uri, r.name) for r in listed.resources] == [("file:///a.txt", "a")]
    assert [c.model_dump(by_alias=True, exclude_none=True) for c in read.contents] == [TEXT_FILE]
    list_stub.verify(times=1)
    read_stub.verify(times=1)


def test_lists_and_gets_prompts_by_name(server: McpServer) -> None:
    # [PY-70, SRV-88, CLIENT-20]
    list_stub = server.mcp("prompts/list").reply_result({"prompts": [{"name": "greet"}]})
    get_stub = (
        server.mcp("prompts/get")
        .prompt_name("greet")
        .reply_result({"messages": [{"role": "user", "content": {"type": "text", "text": "Say hi"}}]})
    )

    async def scenario(client: Client) -> tuple[Any, Any]:
        return await client.list_prompts(), await client.get_prompt("greet")

    listed, prompt = server.session(scenario)

    assert [p.name for p in listed.prompts] == ["greet"]
    assert [(m.role, m.content.model_dump(exclude_none=True)) for m in prompt.messages] == [
        ("user", {"type": "text", "text": "Say hi"})
    ]
    list_stub.verify(times=1)
    get_stub.verify(times=1)


def test_a_result_delivered_as_an_sse_message_event_is_parsed(server: McpServer) -> None:
    # [PY-70, SRV-88, CLIENT-20]
    server.list_tools("stream")
    stub = (
        server.mcp("tools/call")
        .tool_name("stream")
        .reply_result_as_sse({"content": [{"type": "text", "text": "via sse"}]})
    )

    # the SDK matches the response to its request by id, so a result proves the id was echoed
    result = server.session(lambda client: client.call_tool("stream", {}))

    assert [c.model_dump(exclude_none=True) for c in result.content] == [{"type": "text", "text": "via sse"}]
    stub.verify(times=1)


def test_a_json_rpc_error_becomes_mcp_error_with_its_code(server: McpServer) -> None:
    # [PY-70, SRV-88, CLIENT-20]
    stub = server.mcp("tools/call").tool_name("bad").reply_rpc_error(INVALID_PARAMS, "Invalid params")

    with pytest.raises(MCPError) as raised:
        server.session(lambda client: client.call_tool("bad", {}))

    assert raised.value.code == INVALID_PARAMS
    assert "Invalid params" in raised.value.message
    stub.verify(times=1)


def test_ping_resolves_with_an_empty_result(server: McpServer) -> None:
    # [PY-70, SRV-88, CLIENT-20]
    stub = server.mcp("ping").reply_result({})

    with pytest.warns(UserWarning, match="ping is removed"):  # deprecated in the SDK, still the legacy-mode ping
        result = server.session(lambda client: client.send_ping())  # pyright: ignore[reportDeprecated]

    assert result.model_dump(exclude_none=True) == {}
    stub.verify(times=1)


def test_an_http_500_rejects_the_call(server: McpServer) -> None:
    # [PY-70, SRV-88, CLIENT-20, CLIENT-23]
    stub = server.mcp("tools/call").tool_name("down").reply_error(500, message="upstream down")

    with pytest.raises(MCPError) as raised:  # the SDK reports a non-JSON-RPC HTTP failure as an internal error
        server.session(lambda client: client.call_tool("down", {}))

    assert raised.value.code == INTERNAL_ERROR
    stub.verify(times=1)


def test_a_reply_slower_than_the_request_timeout_rejects_with_request_timeout(server: McpServer) -> None:
    # [PY-70, SRV-70, CLIENT-20]
    stub = server.mcp("tools/call").tool_name("slow").reply_tool_text("late", delay=SLOW_REPLY)
    # on timeout the SDK sends a notification/cancelled
    server.accept("notifications/cancelled")

    with pytest.raises(MCPError) as raised:
        server.session(lambda client: client.call_tool("slow", {}, read_timeout_seconds=SHORT_TIMEOUT))

    assert raised.value.code == REQUEST_TIMEOUT
    stub.verify(times=1)
