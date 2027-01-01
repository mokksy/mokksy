"""Representative calls, checked with `pyright --strict`; not collected by pytest."""

from mokksy import (
    ChatApi,
    JsonValue,
    LiveSse,
    LiveStream,
    LiveStub,
    Match,
    ModerationCategory,
    Mokksy,
    MokksyError,
    MokksyScope,
    RecordedRequest,
    RegisteredStub,
    SafetyRating,
    SseScript,
    StreamScript,
    ToolCall,
)


def check() -> None:
    with Mokksy.start(binary="mokksy", timeout=5) as server:
        remote: Mokksy = Mokksy.connect(server.base_url)
        opened: Mokksy = Mokksy.open(url=server.base_url)
        with server.scope() as scope:
            stub: RegisteredStub = (
                scope.post("/items")
                .header("x-key", "v")
                .query("q", "1")
                .body("/a", {"b": [1, None]})
                .body("/t", Match.near(0.7, epsilon=0.01))
                .body("/n", Match.matches("a+"))
                .priority(2)
                .named("items")
                .once()
                .reply_json({"ok": True}, status=201, headers={"x": "y"}, delay=0.5)
            )
            scope.get("/t").reply_text("pong")
            scope.get("/s").reply_status(204)
            scope.get("/r").reply(body="b")
            scope.get("/e").reply_error(500, json={"a": [1]}, retry_after=1)
            scope.register({"path": "/x", "reply": {"kind": "raw"}})
            stub.verify(times=1)
            stub.verify(1)
            stub.verify_at_least(1)
            stub.verify_never()
            requests: list[RecordedRequest] = scope.requests(stub.id)
            value: JsonValue = requests[0].body("/a")
            _ = (value, scope.base_url, stub.match_count(), stub.remove(), scope.remove_stub("id"))
            scope.verify_no_unexpected_requests()
            scope.verify_no_unmatched_stubs()
        usable: MokksyScope = remote
        usable.reset()
        remote.close()
        opened.close()
    try:
        Mokksy.connect("http://localhost:1")
    except MokksyError:
        pass


def accepts(stub: LiveStub[LiveStream]) -> RegisteredStub:
    stub.await_connection(1).send("a")
    return stub


def check_providers(mokksy: MokksyScope) -> None:
    calls = (ToolCall("f", {"a": 1}), ToolCall("g", id="c"))
    chat = mokksy.openai.chat().model("m").temperature(0.7).top_p(0.9).seed(1).max_output_tokens(5)
    chat.user_message_contains("u").system_message_contains("s").reply(tool_call=calls, finish_reason="stop")
    chat.once().reply_stream(["a"], delay=1, chunk_delay=0.1, message_id="id").verify(times=0)
    chat.reply_error(500, message="m", type="t", retry_after=1)
    mokksy.openai.responses().model("m").temperature(0.1).instructions_contains("i").input_contains("x").reply_text(
        "t", tool_call=ToolCall("f")
    )
    mokksy.openai.embeddings().model("m").input_contains("x").reply_embeddings([0.1], (0.2,), delay=1)
    mokksy.openai.moderations().input_contains("x").reply(category=ModerationCategory("c", 0.5, ["text"]))
    mokksy.openai.moderations().reply(flagged=False)
    mokksy.anthropic.messages().model("m").top_k(1).max_output_tokens(3).reply_text("t", finish_reason="end_turn")
    typed_args: dict[str, int] = {"a": 1}
    gemini = mokksy.gemini.generate_content(api_version="v1").model("m").top_k(3).seed(1)
    gemini.reply_text("t", part={"thought": True, "text": "t"}, tool_call=ToolCall("h", typed_args))
    gemini.reply(part={"text": "p"}, usage={"totalTokenCount": 1}, safety_rating=SafetyRating("c", "LOW"))
    gemini.reply(block_reason="SAFETY")
    gemini.reply_stream([], block_reason="SAFETY", chunk_delay=1)
    gemini.reply_error(500, message="m", type="INTERNAL")
    mokksy.gemini.embed_content().model("m").task_type("T").reply_embeddings([1.0])
    mokksy.gemini.vertex("p", "l").count_tokens().model("m").reply(1, cached=1, delay=1)
    chats: list[ChatApi] = [
        mokksy.openai.chat(),
        mokksy.openai.responses(),
        mokksy.anthropic.messages(),
        mokksy.ollama.chat(),
        gemini,
    ]
    for each in chats:
        each.max_output_tokens(1).user_message_contains("u").tool_result_contains("r").reply(tool_call=calls)
        each.reply_text("t", delay=1)
        each.reply_stream(["a"], chunk_delay=1)
        each.reply_error(429, message="m", retry_after=1)
    mokksy.ollama.chat().top_k(1).seed(1).tool_result("f").reply(text="x", finish_reason="length")
    mokksy.ollama.generate().prompt_contains("p").system_contains("s").reply_stream(["a"], chunk_delay=1)
    mokksy.ollama.embed().input_contains("x").reply_embeddings([1.0])
    mokksy.mcp().method("tools/call").tool_name("t").resource_uri("u").reply_tool_text("x", delay=1)
    mokksy.mcp().reply_result_as_sse(None)
    mokksy.mcp().reply_rpc_error(-1, "m")
    mokksy.mcp().reply_error(500, message="m")
    mokksy.a2a().method("m").reply_result({"a": 1}, response_id=1)
    mokksy.a2a().reply_events([{"a": 1}], response_id="x", chunk_delay=1)
    mokksy.a2a().reply_events_then_error([], 1, "m")
    mokksy.a2a().reply_bare_events([])
    script = StreamScript(chunk_delay=1).send("a").send_bytes(b"b").send_raw("c").error("e").close(1000, "bye")
    events = SseScript().send("a", event="e", id="1", retry=1).comment("c").send_raw(b"r").error("e").abort()
    mokksy.sse("/s").reply_script(events)
    # the reply decides the stub's type; an SSE connection is a live stream, so one helper takes both
    accepts(mokksy.sse("/s").reply_live())
    sse: LiveStub[LiveSse] = mokksy.sse("/s").reply_live()
    # a chain keeps the SSE type
    sse.await_connection(1).send("a", id="1").comment("still here").send_raw("x").comment("too")
    mokksy.stream("/s").reply_live().await_connection(1).send("a").close()
    mokksy.web_socket("/ws").on_open().reply(StreamScript()).await_connection(1).send_bytes(b"b")
    mokksy.stream("/s").framing("ndjson").reply_script(script, delay=1)
    mokksy.web_socket("/ws").header("a", "b").on_message().body("/type", "ping").reply(StreamScript())
    mokksy.web_socket("/ws").reply_header("a", "b").header("c", "d").on_open().reply(script)
    mokksy.agent_card({"name": "n"}, prefix="/p", delay=0.1)
