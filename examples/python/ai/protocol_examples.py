"""Snippets of the A2A and MCP pages, run top to bottom by its test."""

from mokksy import MokksyServer

mokksy = MokksyServer.start()

# snips-start: python_a2a_message
mokksy.a2a().method("SendMessage").reply_result({"task": {"id": "t1"}})
# snips-end: python_a2a_message

# snips-start: python_a2a_card
mokksy.agent_card({"name": "Test agent"})
# snips-end: python_a2a_card

# snips-start: python_a2a_errors
mokksy.a2a().method("GetTask").reply_rpc_error(-32001, "Task not found")
# snips-end: python_a2a_errors

# snips-start: python_a2a_stream
(
    mokksy.a2a()
    .method("SendStreamingMessage")
    .delay_between_chunks(0.05)
    .reply_events([{"statusUpdate": {"taskId": "t1"}}])
)
# snips-end: python_a2a_stream

# snips-start: python_mcp_stubs
mokksy.mcp().method("tools/call").tool_name("weather").reply_tool_text("Sunny")
mokksy.mcp().method("tools/list").reply_result({"tools": []})
mokksy.mcp().method("resources/read").resource_uri("file:///x").reply_rpc_error(-32002, "Resource not found")
# snips-end: python_mcp_stubs

mokksy.close()
