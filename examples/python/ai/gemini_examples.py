# pyright: basic
"""Snippets of the Gemini page, run top to bottom by its test."""

from mokksy import MokksyServer

mokksy = MokksyServer.start()

# snips-start: python_gemini_vertex_client
from google import genai
from google.genai import types
from google.oauth2.credentials import Credentials

client = genai.Client(
    vertexai=True,
    project="my-project",
    location="us-central1",
    credentials=Credentials("dummy-token"),
    http_options=types.HttpOptions(base_url=mokksy.base_url),
)
# snips-end: python_gemini_vertex_client

# snips-start: python_gemini_vertex
model = "gemini-2.0-flash"
vertex = mokksy.gemini.vertex("my-project", "us-central1")
vertex.generate(model).user_message_contains("say 'Hello!'").reply_text("Hello!")

response = client.models.generate_content(model=model, contents="Just say 'Hello!'")
assert response.text == "Hello!"
# snips-end: python_gemini_vertex

# snips-start: python_gemini_stream
(
    mokksy.gemini.vertex("my-project", "us-central1")
    .generate("gemini-2.0-flash")
    .user_message_contains("count")
    .delay_between_chunks(0.05)
    .reply_stream(["One", ", two", ", three"])
)

for chunk in client.models.generate_content_stream(model="gemini-2.0-flash", contents="count to three"):
    print(chunk.text or "", end="", flush=True)
# snips-end: python_gemini_stream

# snips-start: python_gemini_api_key
from google import genai
from google.genai import types

model = "gemini-2.0-flash"
mokksy.gemini.generate(model).user_message_contains("say hello").reply_text("Hello!")

with genai.Client(
    api_key="test-key",
    http_options=types.HttpOptions(base_url=mokksy.base_url),
) as client:
    result = client.models.generate_content(model=model, contents="Just say hello")
    assert result.text == "Hello!"
# snips-end: python_gemini_api_key

# snips-start: python_gemini_api_version
mokksy.gemini.generate("gemini-2.0-flash", api_version="v1beta").reply_text("Hello!")
# snips-end: python_gemini_api_version

mokksy.close()
