from collections.abc import Callable
from typing import Any

from fake_admin import FakeAdmin

from mokksy import MokksyClient, StreamScript
from mokksy._stub import RegisteredStub


def test_builder_methods_return_copies_so_a_prefix_can_be_reused(fake_registry: FakeAdmin) -> None:
    # [CLIENT-93]
    client = MokksyClient("http://mokksy.invalid")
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
            .body_contains("b")
            .user_message_contains("u")
            .tool_call("t")
            .finish_reason("length")
            .delay(1)
            .delay_between_chunks(1)
            .record_response(True)
        ),
        text,
    )
    check(
        client.gemini.generate("m").tool_call("a"),
        lambda p: (
            p.tool_call("b")
            .part({"text": "p"})
            .safety_rating("c", "LOW")
            .usage({"totalTokenCount": 1})
            .finish_reason("MAX_TOKENS")
        ),
        text,
    )
    check(
        client.openai.moderation().category("a", 1),
        lambda p: p.category("b", 1),
        lambda p: p.reply_flagged(True),
    )
    check(
        client.web_socket("/ws").reply_header("a", "1"),
        lambda p: p.reply_header("b", "2").on_open(StreamScript().chunk("hi")),
        lambda p: p.reply_web_socket(),
    )
    check(client.stream("/s"), lambda p: p.framing("ndjson"), lambda p: p.reply_live())
    check(client.a2a(), lambda p: p.response_id(1).method("m"), lambda p: p.reply_result({}))
