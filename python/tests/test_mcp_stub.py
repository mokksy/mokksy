import uuid

from raw_http import post, rpc

from mokksy import MokksyClient


def test_mcp_echoes_string_id_and_matches_tool(mokksy: MokksyClient) -> None:
    # [SRV-88, PY-40, CLIENT-20]
    path = f"/mcp-{uuid.uuid4()}"
    stub = mokksy.mcp(path).method("tools/call").tool_name("echo").reply_tool_text("pong")
    r = post(mokksy, path, rpc("tools/call", "req-1", name="echo", arguments={}))
    assert r.json() == {
        "jsonrpc": "2.0",
        "id": "req-1",
        "result": {"content": [{"type": "text", "text": "pong"}], "isError": False},
    }
    assert post(mokksy, path, rpc("tools/call", 2, name="other")).status_code == 404
    stub.verify(times=1)
