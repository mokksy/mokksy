# Python client

The `mokksy` package lets Python tests start the Rust mock server or connect to a running instance, configure stubs, and point the SDK under test at `base_url`. Python adopts the shared requirements CLIENT-10 through CLIENT-13, CLIENT-20 through CLIENT-36, CLIENT-40 through CLIENT-42, CLIENT-50, CLIENT-51 and CLIENT-60 through CLIENT-63 and CLIENT-66 through CLIENT-68, and CLIENT-80, CLIENT-81, CLIENT-82, CLIENT-84 through CLIENT-86 and CLIENT-93, CLIENT-94 through CLIENT-117, CLIENT-119, CLIENT-120, CLIENT-123 and CLIENT-124, as applicable. It excludes CLIENT-64 (the TypeScript `dist/`; PY-12 is the analog) and CLIENT-65 (`shared()`; the pytest session fixture replaces it). [Client contract](clients.md) · [AI-Mocks provider contract](ai-mocks.md) · [Server contract](mokksy.md)

The first release exposes a synchronous control API. Async SDK tests can configure stubs in a synchronous pytest fixture and use the fixture's URL with their async SDK.

## Python API

- **PY-1** MUST — Use `snake_case` for public methods and attributes, with read-only `base_url: str` and `RegisteredStub.id: str` properties. Raise `MokksyError` for failures the shared contract identifies as `IllegalStateException`, and preserve `AssertionError` for failed verifications.
- **PY-2** MUST — Declare Python 3.13 or newer in package metadata. Use `httpx` as the sole direct runtime dependency. Ship inline public types and a `py.typed` marker. Check representative calls against the installed package with Pyright in strict mode. [Python release lifecycle](https://devguide.python.org/versions/) · [Typing Python libraries](https://typing.python.org/en/latest/guides/libraries.html)

## Packaging

- **PY-10** MUST — Build platform wheels with maturin's `bin` bindings from `rust/crates/mokksy`. Each wheel ships the pure-Python client and the executable for one of the four targets in [binaries.yml](../.github/workflows/binaries.yml). (manual)
- **PY-11** MUST — Derive the wheel version from the Cargo package version using PEP 440 notation (`1.0.0-rc.1` becomes `1.0.0rc1`). (manual)
- **PY-12** MUST — From a wheel installed in a fresh virtual environment outside the checkout, `mokksy --version` reports the bundled executable's version and `Mokksy.start()` works with `MOKKSY_BIN` unset. (manual)

## Start, connect and clean up

- **PY-20** MUST — `Mokksy.start(*, binary=None, timeout=10.0)` launches the executable with `--port 0 --exit-on-stdin-eof` and returns a client that owns the process, with the URL from the readiness line defined by SRV-2.
- **PY-21** MUST — Accept a string or path object for `binary` under CLIENT-13. For default lookup, search for a Cargo debug or release build under `rust/target` in the working directory or a parent, then the wheel's executable, then `mokksy` on `PATH`.
- **PY-22** MUST — Raise `MokksyError` with the executable and failure reason if launch fails, the process exits before readiness, the readiness line is invalid, or the startup deadline expires. Reap any child started by the failed call before returning the error.
- **PY-23** MUST — Expose local server request logs through Python's `mokksy.server` logger without configuring root logging. Arrange for the child's stdin to close when the interpreter exits, so SRV-4 stops the process.
- **PY-24** MUST — Both the local client returned by `Mokksy.start()` and the remote client returned by `Mokksy.connect(url)` support `with`, as does the `MokksyScope` returned by `scope()`. Entering yields the client. Exiting calls `close()` on success or exception and lets the body exception propagate. Repeated `close()` calls after a successful one have no effect.

- **PY-25** MUST — Expose CLIENT-12 as `Mokksy.open(*, url=None, binary=None)` with the context manager behavior in PY-24.

## Stubs and request assertions

- **PY-30** MUST — Expose the CLIENT-35 journal as lists of typed `RecordedRequest` objects. `body()` returns the journaled value as native Python JSON data. `body(pointer)` returns `None` for a missing value, an invalid escape, or an invalid array index, and raises `ValueError` for a nonempty pointer without a leading slash.
- **PY-31** MUST — `RegisteredStub.verify(times)` raises `TypeError` for a boolean or other non-integer and `ValueError` for a negative integer. Its mismatch diagnostic follows CLIENT-34 and remains active under `python -O`.
- **PY-40** MUST — Expose the provider groups as the properties `openai`, `anthropic`, `gemini` and `ollama` of `MokksyScope`, with endpoint builders called as methods, for example `mokksy.openai.chat()`. Gemini follows GEMINI-1, GEMINI-2 and GEMINI-11 through `mokksy.gemini.generate_content()`, `embed_content()`, `count_tokens()` (each with `api_version=None` and `.model(name)`) and `mokksy.gemini.vertex(project, location)`. Use `mcp(path="/mcp")`, `a2a(path="/")` and `agent_card(card, *, prefix="", delay=0)` for the protocol helpers.
- **PY-41** MUST — Accept native Python JSON values for structured matchers and replies. `body(pointer, value)` matches the value directly, including Python strings as JSON strings, and raises `ValueError` for `None` (CLIENT-98). `get(path).reply_json(value, *, status=200, headers=None, delay=0)` sends JSON with `application/json` and follows the body-status rules in CLIENT-26. `register(json)` accepts a JSON-compatible mapping or verbatim JSON text, returns the ID under CLIENT-22, and lets the server validate the raw input.
- **PY-42** MUST — The HTTP verb methods return an HTTP stub with `reply(*, status, body, headers, delay)` (at least one of the first three), `reply_text(text, *, status=200, headers=None, delay=0)` and `reply_status(status, *, headers=None, delay=0)` (an empty body), following CLIENT-26. A status outside 200 through 599, or a body on 204, 205 or 304, raises `ValueError`.
- **PY-43** MUST — Express public delays and timeouts in seconds, accepting integers and floats. Send delays as whole milliseconds, truncating sub-millisecond fractions. Raise `ValueError` for negative durations and for non-finite durations or JSON values (NaN, infinity) before making an admin request.
- **PY-44** MUST — `Mokksy.connect(url)` raises `ValueError` for a URL that is not an absolute `http` or `https` URL, before any request.
- **PY-50** MUST — Expose scripted and live replies through `stream(path)`, following CLIENT-60 through CLIENT-63.
- **PY-51** MUST — Name the handle `Mokksy` and the scoped handle `MokksyScope`; `Mokksy` is a subclass, so it can be used wherever a scope is expected, and `scope()` exists only on `Mokksy`. Tool calls, moderation categories and safety ratings are the frozen dataclasses `ToolCall`, `ModerationCategory` and `SafetyRating`; an argument that takes one value or several takes one value or a non-empty tuple. Durations are seconds.

## pytest

- **PY-60** MUST — Discover the plugin through the `pytest11` entry point. On first use, the session-scoped `mokksy_server` fixture obtains a `Mokksy` client under CLIENT-12 and closes the client at teardown. The function-scoped `mokksy` yield fixture yields a new `MokksyScope` per test and closes it even when the test fails. Both fixtures are opt-in through fixture requests. `import mokksy` and the standalone API work without pytest installed. [pytest plugin discovery](https://docs.pytest.org/en/stable/how-to/writing_plugins.html#making-your-plugin-installable-by-others) · [Fixture teardown](https://docs.pytest.org/en/stable/how-to/fixtures.html#teardown-cleanup-aka-fixture-finalization)
- **PY-61** MUST — With `pytest-xdist`, reuse one session fixture per worker that requests it. [xdist fixture scope](https://pytest-xdist.readthedocs.io/en/stable/how-to.html#making-session-scoped-fixtures-execute-only-once)

### Example

Point the HTTP client or provider SDK at the fixture's scoped URL.

```python
import httpx

from mokksy import MokksyScope


def test_inventory(mokksy: MokksyScope) -> None:
    inventory = mokksy.get("/inventory").reply_json({"available": 3})

    with httpx.Client(base_url=mokksy.base_url) as client:
        response = client.get("/inventory")

    assert response.status_code == 200
    assert response.json() == {"available": 3}
    inventory.verify(times=1)
```

Outside pytest, the same test body can run inside `with Mokksy.start() as mokksy:`. Use `with server.scope() as mokksy:` when several tests share a running server.

## Conformance

- **PY-70** MUST — Run provider integration tests against the real Rust server using `openai`, `anthropic`, `google-genai`, `ollama`, `mcp` and `a2a-sdk`. Cover the applicable scenarios in the [TypeScript SDK examples](../typescript/examples), including successful replies, tool calls, full stream consumption, HTTP 400, 429 and 500 responses, delayed-reply timeouts, and MCP and A2A discovery and JSON-RPC behavior. Assert the SDK-visible results or exception types and use the request journal to confirm which stubs matched. If the Python A2A SDK lacks the required protocol version, record the missing version and affected scenarios as an explicit conformance gap.
- **PY-71** MUST — Run the pytest suite on the minimum and latest stable Python releases. Parametrize equivalent cases, disable SDK retries where the test expects one request, and use bounded timeouts for streaming and concurrency tests. Tag tests with the requirement IDs each test verifies. (manual)
