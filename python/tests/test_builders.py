from collections.abc import Callable
from typing import Any

from fake_admin import FakeAdmin

from mokksy import JsonValue, Mokksy, RegisteredStub, StreamScript


def test_builder_methods_return_copies_so_a_prefix_can_be_reused(fake_registry: FakeAdmin) -> None:
    # [CLIENT-93]
    client = Mokksy("http://mokksy.invalid")
    client.register = fake_registry.register  # type: ignore[method-assign]

    def check(prefix: Any, derive: Callable[[Any], Any], reply: Callable[[Any], RegisteredStub]) -> None:
        for stub in (prefix, derive(prefix), prefix):
            reply(stub)
        before, derived, after = fake_registry.registered[-3:]
        assert derived != before
        assert after == before

    def text(stub: Any) -> RegisteredStub:
        return stub.reply_text("x")

    check(
        client.openai.chat().model("m"),
        lambda p: (
            p.once()
            .header("h", "1")
            .query("q", "1")
            .body_contains("b")
            .body("/a", 1)
            .user_message_contains("u")
            .priority(3)
            .named("n")
            .record_response(True)
        ),
        text,
    )
    check(client.gemini.generate_content(), lambda p: p.model("m").tool_result("t").top_k(1), text)
    check(client.gemini.count_tokens(), lambda p: p.model("m"), lambda p: p.reply(1))
    check(
        client.web_socket("/ws").reply_header("a", "1"),
        lambda p: p.reply_header("b", "2"),
        lambda p: p.on_open().reply(StreamScript()),
    )
    check(client.stream("/s"), lambda p: p.framing("ndjson"), lambda p: p.reply_live())
    check(client.a2a(), lambda p: p.method("m"), lambda p: p.reply_result({}))


def test_scripts_are_immutable() -> None:
    # [PY-51, CLIENT-93, CLIENT-113]
    empty = StreamScript(chunk_delay=0.005)
    data: dict[str, JsonValue] = {"n": 1}
    sent = empty.send(data)
    data["n"] = 2
    ended = sent.close(1000)
    steps: Any = ended.steps()
    steps[0]["data"]["n"] = 3

    assert empty.steps() == []
    assert sent.steps() == [{"action": "send", "data": {"n": 1}}]
    assert ended.steps() == [{"action": "send", "data": {"n": 1}}, {"action": "close", "code": 1000}]
    assert ended.chunk_delay == 0.005
    assert not hasattr(ended, "send")
