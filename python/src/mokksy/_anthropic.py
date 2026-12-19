from typing import Self

from mokksy._chat import ChatStub
from mokksy._stub import StubAdmin


class AnthropicMessagesStub(ChatStub):
    """Anthropic messages; unlike OpenAI chat it can match `top_k`."""

    _kind = "anthropic.messages"
    _system_path = "/system"
    _max_tokens_path = "/max_tokens"

    def top_k(self, value: int) -> Self:
        return self.match_equals("/top_k", value)

    def tool_result_contains(self, text: str) -> Self:
        """A tool result in the history contains `text`."""
        return self.match_contains("/messages/*/content/[type=tool_result]/content", text)


class Anthropic:
    """The Anthropic endpoints of a client: `client.anthropic.messages()`."""

    def __init__(self, admin: StubAdmin) -> None:
        self._admin = admin

    def messages(self) -> AnthropicMessagesStub:
        return AnthropicMessagesStub(self._admin, "/v1/messages")
