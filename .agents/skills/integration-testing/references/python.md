# Python integration tests

Follow the [Python client specification](../../../../specs/python-client.md) for the API and conformance requirements.

- Use the session-scoped `mokksy_server` and function-scoped `mokksy` fixtures; `mokksy` is a `MokksyScope`. With pytest-xdist, the session fixture belongs to the worker. Use two scopes on the same server to prove isolation across tests sharing a server.
- Use pytest's plain assertions, `pytest.raises` and parametrization. Perform synchronous stub setup through the fixture before awaiting an async provider SDK. Keep polling or other blocking control operations outside the event loop when the loop must also drive the SDK.
- Point the SDK at `mokksy.base_url` and use its context manager for cleanup where available. Assert parsed JSON as native Python values and use the scoped journal or `RegisteredStub.verify(times=…)` to check requests before teardown.
- Run provider examples with the SDK's own timeout and retry controls. Follow the Python spec for official SDK coverage and record protocol-version gaps explicitly.
