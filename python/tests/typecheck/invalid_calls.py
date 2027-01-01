"""Calls that must not type-check, checked with `pyright`; not collected by pytest.

An ignore that stops being needed is an error here, so every line is proof that the call is rejected.
"""

# pyright: reportUnnecessaryTypeIgnoreComment=true

from mokksy import (
    ChatApi,
    LiveSse,
    LiveStub,
    Match,
    Mokksy,
    MokksyScope,
    RegisteredStub,
    SseScript,
    StreamScript,
    ToolCall,
)


def takes_sse(stub: LiveStub[LiveSse]) -> None:
    stub.await_connection(1).comment("c")


def invalid_calls(mokksy: Mokksy, scope: MokksyScope, stub: RegisteredStub, chat: ChatApi) -> None:
    # CLIENT-108 (manual)
    openai = mokksy.openai.chat()
    gemini = mokksy.gemini.generate_content()

    # an empty reply
    openai.reply()  # pyright: ignore[reportCallIssue]
    openai.reply(delay=1)  # pyright: ignore[reportCallIssue]
    openai.reply(finish_reason="stop")  # pyright: ignore[reportCallIssue]
    chat.reply()  # pyright: ignore[reportCallIssue]
    mokksy.openai.responses().reply()  # pyright: ignore[reportCallIssue]
    gemini.reply(finish_reason="STOP")  # pyright: ignore[reportCallIssue]
    mokksy.ollama.chat().reply()  # pyright: ignore[reportCallIssue]
    mokksy.ollama.generate().reply()  # pyright: ignore[reportCallIssue]
    mokksy.openai.moderations().reply()  # pyright: ignore[reportCallIssue]
    mokksy.get("/x").reply()  # pyright: ignore[reportCallIssue]
    mokksy.openai.embeddings().reply_embeddings()  # pyright: ignore[reportCallIssue]
    mokksy.gemini.embed_content().reply_embeddings()  # pyright: ignore[reportCallIssue]

    # chunk delay on a whole reply
    openai.reply(text="x", chunk_delay=1)  # pyright: ignore[reportCallIssue]
    openai.reply_text("x", chunk_delay=1)  # pyright: ignore[reportCallIssue]
    gemini.reply_text("x", chunk_delay=1)  # pyright: ignore[reportCallIssue]
    mokksy.get("/x").reply_text("x", chunk_delay=1)  # pyright: ignore[reportCallIssue]
    mokksy.stream("/s").reply_live(chunk_delay=1)  # pyright: ignore[reportCallIssue]
    # a script of one protocol is not the reply of the other
    mokksy.sse("/s").reply_script(StreamScript())  # pyright: ignore[reportArgumentType]
    mokksy.stream("/s").reply_script(SseScript())  # pyright: ignore[reportArgumentType]
    mokksy.web_socket("/ws").on_open().reply(SseScript())  # pyright: ignore[reportArgumentType]
    # only server-sent events have event names
    StreamScript().send("a", event="e")  # pyright: ignore[reportCallIssue]
    # a scripted reply holds no connection
    mokksy.sse("/s").reply_script(SseScript()).await_connection(1)  # pyright: ignore
    takes_sse(mokksy.stream("/s").reply_live())  # pyright: ignore[reportArgumentType]

    # an empty tool-call list, and a list that may be empty
    openai.reply(tool_call=())  # pyright: ignore[reportArgumentType]
    openai.reply_stream([], tool_call=())  # pyright: ignore[reportArgumentType]
    openai.reply_text("x", tool_call=[ToolCall("f")])  # pyright: ignore[reportArgumentType]

    # a blocked prompt has no content
    gemini.reply(text="a", block_reason="SAFETY")  # pyright: ignore[reportCallIssue]
    gemini.reply(tool_call=ToolCall("f"), block_reason="SAFETY")  # pyright: ignore[reportCallIssue]
    gemini.reply(part={"text": "p"}, block_reason="SAFETY")  # pyright: ignore[reportCallIssue]
    gemini.reply_text("a", block_reason="SAFETY")  # pyright: ignore[reportCallIssue]
    gemini.reply_stream(["a"], block_reason="SAFETY")  # pyright: ignore[reportArgumentType]
    gemini.reply_stream([], block_reason="SAFETY", tool_call=ToolCall("f"))  # pyright: ignore[reportCallIssue]

    # the handshake header has no message to go with
    mokksy.web_socket("/ws").reply_header("a", "b").on_message()  # pyright: ignore
    mokksy.web_socket("/ws").reply_header("a", "b").header("c", "d").on_message()  # pyright: ignore

    # text on a stream or error reply
    openai.reply_stream(["x"], text="x")  # pyright: ignore[reportCallIssue]
    openai.reply_error(500, message="m", text="x")  # pyright: ignore[reportCallIssue]

    # errors
    openai.reply_error(500)  # pyright: ignore[reportCallIssue]
    openai.reply_error(500, "m")  # pyright: ignore[reportCallIssue]
    openai.reply_error(500, message="m", json={})  # pyright: ignore[reportCallIssue]
    mokksy.ollama.chat().reply_error(500, message="m", type="t")  # pyright: ignore[reportCallIssue]
    mokksy.ollama.embed().reply_error(500, message="m", type="t")  # pyright: ignore[reportCallIssue]
    chat.reply_error(500, message="m", type="t")  # pyright: ignore[reportCallIssue]
    mokksy.get("/x").reply_error(500, message="m", json={})  # pyright: ignore[reportCallIssue]
    mokksy.get("/x").reply_error(500)  # pyright: ignore[reportCallIssue]
    mokksy.get("/x").reply_error(500, message="m", type="t")  # pyright: ignore[reportCallIssue]

    # matchers only where the provider's API has the field
    mokksy.anthropic.messages().seed(1)  # pyright: ignore
    openai.top_k(1)  # pyright: ignore
    mokksy.ollama.generate().user_message_contains("x")  # pyright: ignore
    mokksy.openai.responses().reply_text("x", finish_reason="stop")  # pyright: ignore[reportCallIssue]
    mokksy.ollama.embed().reply_text("x")  # pyright: ignore
    mokksy.web_socket("/ws").on_message().reply_error(500, message="m")  # pyright: ignore
    mokksy.web_socket("/ws").on_open().once()  # pyright: ignore

    # a scope inside a scope
    scope.scope()  # pyright: ignore
    mokksy.scope().scope()  # pyright: ignore

    # verify before a reply, and a destination
    openai.verify(1)  # pyright: ignore
    openai.reply_text("x", to=mokksy)  # pyright: ignore[reportCallIssue]
    stub.verify()  # pyright: ignore[reportCallIssue]

    # an ended script
    StreamScript().send("a").close().send("b")  # pyright: ignore
    StreamScript().abort().error("x")  # pyright: ignore

    Match({})  # pyright: ignore[reportCallIssue]
