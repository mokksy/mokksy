from typing import Self

from mokksy._chat import MessageChatStub
from mokksy._reply import require_int
from mokksy._stub import StubAdmin


class AnthropicMessagesStub(MessageChatStub):
    """Anthropic messages; unlike OpenAI chat it can match `top_k`."""

    _provider = "anthropic"
    _kind = "anthropic.messages"
    _max_tokens = "/max_tokens"
    _system_message = "/system"
    _tool_result = "/messages/*/content/[type=tool_result]/content"

    def top_k(self, value: int) -> Self:
        require_int(value, "top_k")
        return self._only("/top_k", value)

    def user_id(self, value: str) -> Self:
        """Matches `metadata.user_id`."""
        return self._only("/metadata/user_id", value)


class Anthropic:
    """The Anthropic endpoints, `mokksy.anthropic`."""

    def __init__(self, admin: StubAdmin) -> None:
        self._admin = admin

    def messages(self) -> AnthropicMessagesStub:
        return AnthropicMessagesStub(self._admin, "/v1/messages")
