# mokksy (Python)

Start the [Mokksy](https://mokksy.dev) mock server and register stubs for OpenAI, Anthropic, Gemini, Ollama, MCP and
A2A from Python tests. The real provider SDK under test talks to the mock; this client only registers stubs and reads
the request journal. Requires Python 3.13+. The only dependency is `httpx`.

## Install

```sh
pip install mokksy
```

The wheel bundles the `mokksy` executable for the platform (Linux x86_64 and aarch64, macOS aarch64, Windows x86_64), so there is
nothing else to install. `MokksyServer.start()` runs the first executable it finds:

1. the `binary=` argument
2. `MOKKSY_BIN`
3. `rust/target/{debug,release}/mokksy` in the working directory or its parents
4. the wheel's executable
5. `mokksy` on `PATH`

## pytest

The package registers a pytest plugin (`mokksy.pytest_plugin`). Nothing starts unless a test asks for a fixture:

| Fixture         | Scope    | What it gives                                                                                |
|-----------------|----------|----------------------------------------------------------------------------------------------|
| `mokksy_server` | session  | One server per session (per worker under `pytest-xdist`), from `MokksyClient.open()`         |
| `mokksy`        | function | A private scope of that server, reset at teardown even when the test fails                    |

```python
import httpx
from mokksy import MokksyClient


def test_inventory(mokksy: MokksyClient) -> None:
    mokksy.stub("GET", "/inventory").reply_json({"available": 3})

    assert httpx.get(f"{mokksy.base_url}/inventory").json() == {"available": 3}
```

Point the SDK under test at `mokksy.base_url`. Stubs of one scope answer only requests sent to that `base_url`, so tests
can run in parallel against the shared server. To opt out of the plugin, run `pytest -p no:mokksy.pytest_plugin`.

## Standalone

```python
import httpx
from mokksy import MokksyServer

with MokksyServer.start() as mokksy:  # launches a process and stops it on exit
    mokksy.stub("GET", "/ping").reply_text("pong")
    print(httpx.get(f"{mokksy.base_url}/ping").text)  # pong
```

`MokksyClient.open()` connects to `MOKKSY_URL` when it is set and launches a local server otherwise; pass `url=` or
`binary=` to override the environment. `MokksyClient.connect(url)` only connects. Closing a client stops a server it
launched and leaves a connected one running. `client.scope()` returns a private view of the same server (a context
manager that resets on exit).

## Plain HTTP stubs

`stub(method, path)` returns an `HttpStub`:

```python
mokksy.stub("GET", "/text").reply_text("pong")                                    # 200 text/plain
mokksy.stub("GET", "/json").reply_json({"ok": True}, status=201, headers={"x-id": "1"})
mokksy.stub("DELETE", "/item").reply_status(204)
mokksy.stub("POST", "/items").header("x-key", "secret").match_equals("/kind", "a").once().delay(0.5).reply_text("late")
```

Matchers: `header(name, value)`, `body_contains(text)`, `match_equals(json_pointer, value)`,
`match_contains(json_pointer, text)`, `match_near(json_pointer, number, epsilon=None)`. `once()` makes a stub match a
single request. `delay(seconds)` and `delay_between_chunks(seconds)` take seconds as `int` or `float`.

## Providers

| Accessor                         | Builders and examples                                                                                              |
|----------------------------------|--------------------------------------------------------------------------------------------------------------------|
| `mokksy.openai`                  | `.chat()`, `.responses()`, `.embeddings()`, `.moderation()`                                                         |
| `mokksy.anthropic`               | `.messages()`                                                                                                       |
| `mokksy.gemini`                  | `.generate(model)`, `.embed(model)`, `.vertex(project, location)`                                                   |
| `mokksy.ollama`                  | `.chat()`, `.generate()`, `.embed()`                                                                                |
| `mokksy.mcp(path="/mcp")`        | `.method(name)`, `.tool_name()`, `.prompt_name()`, `.resource_uri()`, then `reply_result`, `reply_tool_text`, `reply_rpc_error`, `reply_result_as_sse` |
| `mokksy.a2a(path="/")`           | `.method(name)`, `.response_id()`, then `reply_result`, `reply_rpc_error`, `reply_events`, `reply_events_then_error`, `reply_bare_events` |
| `mokksy.agent_card(card)`        | Serves an A2A agent card at `<prefix>/.well-known/agent-card.json`                                                  |

Gemini stubs use the SDK's default API version, `v1` (`v1beta1` on Vertex AI); pass `api_version="v1beta"` for older SDKs
or LangChain4j.

```python
model = "gpt-6-luna"
mokksy.openai.chat().model(model).user_message_contains("say hello").reply_text("Hello!")
mokksy.openai.chat().model(model).tool_call("get_weather", {"city": "Tallinn"}).reply_tool_calls()
mokksy.openai.responses().model(model).tool_call("get_weather", {"city": "Tallinn"}).reply_tool_calls()
mokksy.openai.embeddings().model("text-embedding-3-small").reply_embeddings([0.1, 0.2], [0.3, 0.4])
mokksy.anthropic.messages().model("claude-sonnet-4-5").top_k(5).reply_text("Hi")
mokksy.gemini.generate("gemini-2.0-flash").user_message_contains("hi").reply_text("Hello")
mokksy.gemini.generate("gemini-2.0-flash").tool_result("get_weather").reply_text("It is sunny.")
mokksy.gemini.generate("gemini-2.0-flash").reply_blocked("SAFETY")  # no candidates, only promptFeedback
mokksy.gemini.generate("gemini-2.0-flash").reply_token_count(1234)
mokksy.gemini.embed("gemini-embedding-001").task_type("RETRIEVAL_QUERY").reply_embeddings([0.1, 0.2])
mokksy.gemini.vertex("p", "us-central1").generate("gemini-2.0-flash").reply_text("Hello")
mokksy.ollama.chat().model("llama3.2").reply_text("Hi")
mokksy.mcp().method("tools/call").tool_name("add").reply_tool_text("3")
```

The chat builders of every provider share `max_output_tokens`, `user_message_contains`, `system_message_contains`,
`tool_result_contains` and `tool_call` (see `ChatApi`), and also match `temperature` and `top_p`. On all but Gemini,
`reply_text` answers `stream: false` requests and `reply_stream(chunks)` answers `stream: true` ones.

## Streams

Provider streams: `reply_stream(["All", " we", " need"])`, with `delay_between_chunks(0.01)` for a pause between chunks.

For any `POST` path, `stream(path)` serves SSE (default), NDJSON or raw chunks, scripted or driven live from the test:

```python
from mokksy import Framing, StreamScript

mokksy.stream("/events").reply_script(StreamScript().chunk("hello").chunk({"n": 1}, delay=0.1).error("boom"))

mokksy.stream("/live").framing(Framing.NDJSON).reply_live()
live = mokksy.await_live_stream("/live", timeout=5)  # after the client under test has connected
live.chunk({"n": 1}).close()  # also: error(message), abort()
```

## WebSockets

`web_socket(path)` scripts what the server sends and `web_socket_message(path)` answers messages;
`await_web_socket(path, timeout)` drives an open socket from the test:

```python
mokksy.web_socket("/realtime").on_open(StreamScript().chunk({"type": "session.created"})).reply_web_socket()
reply = (
    mokksy.web_socket_message("/realtime")
    .match_equals("/type", "response.create")
    .reply_messages(StreamScript().chunk({"type": "response.done"}))
)
# ...the code under test connects and sends a message...
connection = mokksy.await_web_socket("/realtime", timeout=5)
connection.await_message().body("/type")  # "response.create"; .binary is False for a text frame
reply.verify(1)
connection.close(1000, "done")  # also: send, send_bytes, abort
```

## Errors

`reply_error(status, body, content_type="application/json")` is on every stub:

```python
mokksy.openai.chat().model(model).reply_error(429, '{"error": {"message": "slow down"}}')
```

Malformed calls raise `ValueError` or `TypeError` before any request is sent. Problems talking to the server raise
`MokksyError`. JSON bodies reject NaN and infinity with `ValueError`, because they are not valid JSON.

## Verification and the journal

`reply_*` returns a `RegisteredStub` with `id`, `match_count()`, `requests()`, `remove()` and `verify(times)`. A failed
`verify` raises `AssertionError` listing the unmatched requests that came closest to the stub.

```python
stub = mokksy.stub("GET", "/ping").reply_text("pong")
httpx.get(f"{mokksy.base_url}/ping")
stub.verify(times=1)

mokksy.verify_no_unexpected_requests()  # no request missed every stub
mokksy.verify_no_unexpected_messages()  # nor any WebSocket message
mokksy.verify_no_unmatched_stubs()      # every stub served a request
for request in mokksy.requests():       # RecordedRequest: method, path, headers, query, body(pointer=None)
    print(request.method, request.path, request.body("/model"))
```

To wait for what the code under test does later, or check order, query events. Waits default to 5 seconds.

```python
payments = EventQuery.request("/payments").match_equals("/currency", "EUR")
mokksy.await_events(payments, 2)                 # also await_event, stub.await_requests(times)
mokksy.verify_no_events(EventQuery.request("/refunds"), during=1)
mokksy.verify_order(EventQuery.request("/authorize"), EventQuery.request("/capture"))
```

`EventQuery` also has `stub`, `after`, `match_contains`, `match_near` and `where(predicate)`.

`mokksy.unmatched_requests()`, `mokksy.stubs()`, `mokksy.kinds()` and `mokksy.reset()` are also available.

## Development

```shell
make py-test           # tests and SDK conformance examples (builds the server first)
make py-typecheck      # pyright --strict
make py-package-test   # builds the wheel with maturin and checks it in a fresh venv
```

See [`examples/`](https://github.com/mokksy/mokksy/tree/main/python/examples) for tests with the official OpenAI, Anthropic, Gemini, Ollama, MCP and A2A SDKs.
