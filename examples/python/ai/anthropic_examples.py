"""Snippets of the Anthropic page, run top to bottom by its test."""

from mokksy import MokksyServer

mokksy = MokksyServer.start()

# snips-start: python_anthropic_client
from anthropic import Anthropic

client = Anthropic(api_key="test-key", base_url=mokksy.base_url)
# snips-end: python_anthropic_client

# snips-start: python_anthropic_messages
model = "claude-sonnet-4-5"
mokksy.anthropic.messages().model(model).user_message_contains("say 'Hello!'").reply_text("Hello!")

message = client.messages.create(
    model=model,
    max_tokens=100,
    messages=[{"role": "user", "content": "Just say 'Hello!'"}],
)
assert next(part.text for part in message.content if part.type == "text") == "Hello!"
# snips-end: python_anthropic_messages

# snips-start: python_anthropic_stream
(
    mokksy.anthropic.messages()
    .user_message_contains("count")
    .delay_between_chunks(0.05)
    .reply_stream(["One", ", two", ", three"])
)
# snips-end: python_anthropic_stream

# snips-start: python_anthropic_errors
import json

error = {"type": "overloaded_error", "message": "Overloaded"}
mokksy.anthropic.messages().user_message_contains("boom").reply_error(529, json.dumps({"type": "error", "error": error}))
# snips-end: python_anthropic_errors

mokksy.close()
