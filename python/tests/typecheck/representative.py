"""Representative calls, checked with `pyright --strict`; not collected by pytest."""

from mokksy import ChatApi, JsonValue, MokksyClient, MokksyError, MokksyServer, RecordedRequest, RegisteredStub


def check() -> None:
    with MokksyServer.start(binary="mokksy", timeout=5) as server:
        remote: MokksyClient = MokksyClient.connect(server.base_url)
        opened: MokksyClient = MokksyClient.open(url=server.base_url)
        with server.scope() as scope:
            stub: RegisteredStub = (
                scope.stub("POST", "/items")
                .header("x-key", "v")
                .match_equals("/a", {"b": [1, None]})
                .match_near("/t", 0.7, epsilon=0.01)
                .once()
                .delay(0.5)
                .reply_json({"ok": True}, status=201, headers={"x": "y"})
            )
            scope.stub("GET", "/t").reply_text("pong")
            scope.stub("GET", "/s").reply_status(204)
            scope.register({"path": "/x", "respond": {"kind": "raw"}})
            stub.verify(times=1)
            requests: list[RecordedRequest] = scope.requests(stub.id)
            value: JsonValue = requests[0].body("/a")
            _ = (value, scope.base_url, stub.match_count(), stub.remove(), scope.remove_stub("id"))
            scope.verify_no_unexpected_requests()
            scope.verify_no_unmatched_stubs()
        remote.close()
        opened.close()
    try:
        MokksyClient.connect("http://localhost:1")
    except MokksyError:
        pass


def check_providers(mokksy: MokksyClient) -> None:
    mokksy.openai.chat().model("m").temperature(0.7).top_p(0.9).seed(1).max_output_tokens(5).user_message_contains(
        "u"
    ).system_message_contains("s").finish_reason("stop").tool_call("f", {"a": 1}).tool_call("g").reply_tool_calls()
    mokksy.openai.chat().model("m").once().delay(1).reply_stream(["a"]).verify(times=0)
    mokksy.openai.chat().reply_error(500, "{}")
    mokksy.openai.responses().model("m").temperature(0.1).max_output_tokens(1).instructions_contains(
        "i"
    ).input_contains("x").user_message_contains("u").reply_text("t")
    mokksy.openai.embeddings().model("m").input_contains("x").reply_embeddings([0.1], (0.2,))
    mokksy.openai.moderation().model("m").input_contains("x").category("c", 0.5, ["text"]).reply_flagged(True)
    mokksy.anthropic.messages().model("m").top_k(1).top_p(0.1).max_output_tokens(3).reply_text("t")
    typed_args: dict[str, int] = {"a": 1}
    gemini = mokksy.gemini.generate("m", api_version="v1").top_k(3).seed(1).finish_reason("STOP")
    gemini.part({"thought": True, "text": "t"}).tool_call("h", typed_args).reply_text("t")
    gemini.reply_parts()
    chats: list[ChatApi] = [
        mokksy.openai.chat(),
        mokksy.openai.responses(),
        mokksy.anthropic.messages(),
        mokksy.ollama.chat(),
        gemini,
    ]
    for chat in chats:
        chat.max_output_tokens(1).tool_call("f", {"a": None}, id="c").reply_tool_calls()
        chat.user_message_contains("u").system_message_contains("s").tool_result_contains("r").reply_stream(["a"])
    mokksy.ollama.chat().model("m").temperature(0.1).top_k(1).seed(1).max_output_tokens(1).tool_call(
        "f"
    ).reply_tool_calls()
    mokksy.ollama.generate().prompt_contains("p").system_contains("s").reply_stream(["a"])
    mokksy.ollama.embed().input_contains("x").reply_embeddings([1.0])
    mokksy.mcp().method("tools/call").tool_name("t").prompt_name("p").resource_uri("u").reply_tool_text("x")
    mokksy.mcp("/m").reply_result({"a": [1]})
    mokksy.mcp().reply_result_as_sse(None)
    mokksy.mcp().reply_rpc_error(-1, "m")
    mokksy.a2a().method("m").response_id(1).reply_result({"a": 1})
    mokksy.a2a("/p").response_id("x").reply_events([{"a": 1}])
    mokksy.a2a().reply_events_then_error([], 1, "m")
    mokksy.a2a().reply_bare_events([])
    mokksy.a2a().reply_rpc_error(1, "m")
    card: RegisteredStub = mokksy.agent_card({"name": "n"}, prefix="/p", delay=0.1)
    _ = card
