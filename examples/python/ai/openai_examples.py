"""Snippets of the OpenAI page, run top to bottom by its test."""

from mokksy import MokksyServer

mokksy = MokksyServer.start()

# snips-start: python_openai_client
from openai import OpenAI

client = OpenAI(api_key="test-key", base_url=f"{mokksy.base_url}/v1")
# snips-end: python_openai_client

# snips-start: python_openai_chat
model = "gpt-6-luna"
mokksy.openai.chat().model(model).user_message_contains("say 'Hello!'").reply_text("Hello!")

result = client.chat.completions.create(
    model=model,
    messages=[{"role": "user", "content": "Just say 'Hello!'"}],
)
assert result.choices[0].message.content == "Hello!"
# snips-end: python_openai_chat

# snips-start: python_openai_stream
(
    mokksy.openai.chat()
    .user_message_contains("count")
    .delay_between_chunks(0.05)
    .reply_stream(["One", ", two", ", three"])
)

with client.chat.completions.create(
    model="gpt-6-luna",
    messages=[{"role": "user", "content": "count to three"}],
    stream=True,
) as stream:
    for chunk in stream:
        if chunk.choices:
            print(chunk.choices[0].delta.content or "", end="", flush=True)
# snips-end: python_openai_stream

# snips-start: python_openai_errors
import json

error = {"message": "The server had an error", "type": "server_error"}
mokksy.openai.chat().user_message_contains("boom").reply_error(500, json.dumps({"error": error}))
# snips-end: python_openai_errors

# snips-start: python_openai_responses
mokksy.openai.responses().user_message_contains("weather").reply_text("Sunny")
# snips-end: python_openai_responses

# snips-start: python_openai_tool_calls
(
    mokksy.openai.responses()
    .user_message_contains("weather")
    .tool_call("get_weather", {"city": "Tallinn"})
    .reply_tool_calls()                    # streaming: reply_stream([])
)
# snips-end: python_openai_tool_calls

# snips-start: python_openai_embeddings
mokksy.openai.embeddings().input_contains("fox").reply_embeddings([0.1, 0.2, 0.3])
# snips-end: python_openai_embeddings

# snips-start: python_openai_moderations
(
    mokksy.openai.moderation()
    .input_contains("attack")
    .category("violence", 0.98, ["text"])
    .reply_flagged(True)
)
# snips-end: python_openai_moderations

mokksy.close()
