# mokksy (Python)

Start the [Mokksy](https://mokksy.dev) mock server and register stubs for OpenAI, Anthropic, Gemini, Ollama, MCP and
A2A from Python tests. The real provider SDK under test talks to the mock; this client only registers stubs and reads
the request journal. Requires Python 3.13+. The only dependency is `httpx`.

## Install

```sh
pip install mokksy
```

The wheel bundles the `mokksy` executable for the platform (Linux x86_64 and aarch64, macOS aarch64, Windows x86_64), so there is
nothing else to install. `Mokksy.start()` runs the first executable it finds:

1. the `binary=` argument
2. `MOKKSY_BIN`
3. `rust/target/{debug,release}/mokksy` in the working directory or its parents
4. the wheel's executable
5. `mokksy` on `PATH`

## pytest

The package registers a pytest plugin (`mokksy.pytest_plugin`). Nothing starts unless a test asks for a fixture:

| Fixture         | Scope    | What it gives                                                                                |
|-----------------|----------|----------------------------------------------------------------------------------------------|
| `mokksy_server` | session  | One server per session (per worker under `pytest-xdist`), from `Mokksy.open()`         |
| `mokksy`        | function | A private `MokksyScope` of that server, reset at teardown even when the test fails                    |

```python
import httpx
from mokksy import MokksyScope


def test_inventory(mokksy: MokksyScope) -> None:
    mokksy.get("/inventory").reply_json({"available": 3})

    assert httpx.get(f"{mokksy.base_url}/inventory").json() == {"available": 3}
```

Point the SDK under test at `mokksy.base_url`. Stubs of one scope answer only requests sent to that `base_url`, so tests
can run in parallel against the shared server. To opt out of the plugin, run `pytest -p no:mokksy.pytest_plugin`.

## Standalone

```python
import httpx
from mokksy import Mokksy

with Mokksy.start() as mokksy:  # launches a process and stops it on exit
    mokksy.get("/ping").reply_text("pong")
    print(httpx.get(f"{mokksy.base_url}/ping").text)  # pong
```

`Mokksy.open()` connects to `MOKKSY_URL` when it is set and launches a local server otherwise; pass `url=` or `binary=`
to override the environment. `Mokksy.connect(url)` only connects. Closing a client stops a server it launched and leaves
a connected one running. `mokksy.scope()` returns a `MokksyScope`, a private view of the same server (a context manager
that resets on exit). A `Mokksy` can be used wherever a `MokksyScope` is expected.

## Stubs

A stub reads `mokksy` → provider → endpoint → matchers (any order, all optional) → reply, which registers it. Builders are
immutable, so a prefix can be reused. Reply data are keyword-only arguments of the reply, and durations are seconds.

Closing a scope that holds a builder which was neither extended nor answered fails with `MokksyError`, naming the line
that created it. A `with` block, or a test using the `mokksy` fixture, that already failed only logs it.
A rejected reply leaves its builder unfinished, so this also fails a test that expects the rejection with
`pytest.raises` and never answers the builder.

Matchers on every stub: `body(json_pointer, value_or_match)`, `body_contains(text)`, `header(name, value)`,
`query(name, value)`. A plain value means equals; `Match.contains(text)`, `Match.matches(regex)` and
`Match.near(number, epsilon=1e-6)` are the other conditions. Serving policy: `once()`, `priority(n)`, `named(name)`,
`record_response(flag)`.

### Plain HTTP

`get`, `post`, `put`, `patch`, `delete`, `head` and `options(path)`:

```python
mokksy.get("/text").reply_text("pong")                                  # 200 text/plain
mokksy.get("/json").reply_json({"ok": True}, status=201, headers={"x-id": "1"})
mokksy.get("/xml").reply(body="<a/>", headers={"content-type": "application/xml"})
mokksy.delete("/item").reply_status(204)
mokksy.post("/items").header("x-key", "secret").body("/kind", "a").once().reply_text("late", delay=0.5)
mokksy.get("/down").reply_error(503, message="down", retry_after=2)     # or json={...}
```

### Providers

| Accessor                  | Builders                                                                                     |
|---------------------------|----------------------------------------------------------------------------------------------|
| `mokksy.openai`           | `.chat()`, `.responses()`, `.embeddings()`, `.moderations()`                                 |
| `mokksy.anthropic`        | `.messages()`                                                                                |
| `mokksy.gemini`           | `.generate_content()`, `.embed_content()`, `.count_tokens()`, `.vertex(project, location)`   |
| `mokksy.ollama`           | `.chat()`, `.generate()`, `.embed()`                                                         |
| `mokksy.mcp(path="/mcp")` | `.method()`, `.tool_name()`, then `reply_result`, `reply_tool_text`, `reply_rpc_error`, `reply_result_as_sse` |
| `mokksy.a2a(path="/")`    | `.method()`, then `reply_result`, `reply_rpc_error`, `reply_events`, `reply_events_then_error`, `reply_bare_events` |
| `mokksy.agent_card(card)` | Serves an A2A agent card at `<prefix>/.well-known/agent-card.json`                           |

```python
chat = mokksy.openai.chat().model("gpt-6-luna")
chat.user_message_contains("hello").reply_text("Hello!", finish_reason="stop")
chat.user_message_contains("weather").reply(tool_call=ToolCall("get_weather", {"city": "Tallinn"}))
chat.user_message_contains("count").reply_stream(["1", "2"], chunk_delay=0.01)
chat.user_message_contains("boom").reply_error(429, message="Slow down", retry_after=1)

mokksy.openai.embeddings().reply_embeddings([0.1, 0.2], [0.3, 0.4])
mokksy.openai.moderations().reply(category=ModerationCategory("violence", 0.9), flagged=True)
mokksy.gemini.generate_content().model("gemini-2.0-flash").tool_result("get_weather").reply_text("It is sunny.")
mokksy.gemini.generate_content().reply(block_reason="SAFETY")  # no candidates, only promptFeedback
mokksy.gemini.count_tokens().model("gemini-2.0-flash").reply(1234)
mokksy.gemini.vertex("p", "us-central1").embed_content().model("gemini-embedding-001").reply_embeddings([0.1])
mokksy.mcp().method("tools/call").tool_name("add").reply_tool_text("3")
```

`reply_text` answers `stream: false` requests and `reply_stream(chunks)` answers `stream: true` ones; `reply_error`
answers both with the provider's own error body and has priority 1. The chat builders of every provider share
`model`, `max_output_tokens`, `user_message_contains`, `system_message_contains`, `tool_result_contains`,
`temperature`, `top_p` and the replies (`ChatApi` types all but `model`, `temperature` and `top_p`). OpenAI chat adds
`seed`; Anthropic adds `top_k`; Ollama and Gemini add `top_k`, `seed` and `tool_result(name)`. `tool_call` takes one `ToolCall` or a non-empty tuple of them. A Gemini stub without
`model()` answers every model; Gemini stubs use `api_version="v1"` (`v1beta1` on Vertex AI) unless set.

## Streams

`sse(path)` serves server-sent events to any HTTP method, and `stream(path)` raw (default) or NDJSON chunks to `POST`;
both are scripted or driven live from the test. A script is immutable; after `close` or `abort` it has no further steps.

```python
mokksy.sse("/events").reply_script(
    SseScript().comment("keep-alive").send({"n": 1}, delay=0.1, event="delta", id="1", retry=3).error("boom")
)
mokksy.stream("/download").reply_script(StreamScript().send("part-1").send("part-2", delay=0.1))

live = mokksy.stream("/live").framing(Framing.NDJSON).reply_live()
connection = live.await_connection(timeout=5)  # after the client under test has connected
connection.send({"n": 1}).close()  # also: error(message), send_raw(data), abort()
```

`send_raw` writes bytes outside the framing, to break the protocol.

## WebSockets (experimental)

`web_socket(path).on_open()` scripts what the server sends and `.on_message()` answers messages;
`await_connection(timeout)` of the stub `reply` returns drives an open socket from the test:

```python
realtime = mokksy.web_socket("/realtime").on_open().reply(StreamScript().send({"type": "session.created"}))
reply = (
    mokksy.web_socket("/realtime")
    .on_message()
    .body("/type", "response.create")
    .reply(StreamScript().send({"type": "response.done"}))
)
# ...the code under test connects and sends a message...
connection = realtime.await_connection(timeout=5)
connection.await_message().body("/type")  # "response.create"; .binary is False for a text frame
reply.verify(1)
connection.close(1000, "done")  # also: send, send_bytes, abort
```

`web_socket(path).reply_header(name, value)` adds a handshake response header, and `reply_error` refuses the handshake.

## Errors

Invalid calls are rejected by the type checker where possible, and otherwise raise `ValueError` or `TypeError` before any
request is sent. Problems talking to the server raise `MokksyError`. JSON bodies reject NaN and infinity with
`ValueError`, because they are not valid JSON.

## Verification and the journal

A reply returns a `RegisteredStub` with `id`, `match_count()`, `requests()`, `remove()`, `verify(times)`,
`verify_at_least(times)` and `verify_never()`. A failed verification raises `AssertionError` listing the unmatched
requests that came closest to the stub.

```python
stub = mokksy.get("/ping").reply_text("pong")
httpx.get(f"{mokksy.base_url}/ping")
stub.verify(1)

mokksy.verify_no_unexpected_requests()  # no request missed every stub
mokksy.verify_no_unexpected_messages()  # nor any WebSocket message
mokksy.verify_no_unmatched_stubs()      # every stub served a request
for request in mokksy.requests():       # RecordedRequest: method, path, headers, query, body(pointer=None)
    print(request.method, request.path, request.body("/model"))
```

To wait for what the code under test does later, or check order, query events. Waits default to 5 seconds.

```python
payments = EventQuery.request("/payments").body("/currency", "EUR")
mokksy.await_events(payments, 2)                 # also await_event, stub.await_requests(times)
mokksy.verify_no_events(EventQuery.request("/refunds"), during=1)
mokksy.verify_order(EventQuery.request("/authorize"), EventQuery.request("/capture"))
```

`EventQuery` also has `stub`, `after` and `where(predicate)`.

`mokksy.unmatched_requests()`, `mokksy.stubs()`, `mokksy.kinds()` and `mokksy.reset()` are also available.

## Development

```shell
make py-test           # tests and SDK conformance examples (builds the server first)
make py-typecheck      # pyright --strict
make py-package-test   # builds the wheel with maturin and checks it in a fresh venv
```

See [`examples/`](https://github.com/mokksy/mokksy/tree/main/python/examples) for tests with the official OpenAI, Anthropic, Gemini, Ollama, MCP and A2A SDKs.
