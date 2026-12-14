"""Representative calls, checked with `pyright --strict`; not collected by pytest."""

from mokksy import JsonValue, MokksyClient, MokksyError, MokksyServer, RecordedRequest, RegisteredStub


def check() -> None:
    with MokksyServer.start(binary="mokksy", timeout=5) as server:
        remote: MokksyClient = MokksyClient.connect(server.base_url)
        opened: MokksyClient = MokksyClient.open(url=server.base_url)
        with server.scope() as scope:
            stub: RegisteredStub = (
                scope.stub("POST", "/items")
                .header("x-key", "v")
                .match_equals("/a", {"b": [1, None]})
                .match_near("/t", 0.7, epsilon=0.01)
                .once()
                .delay(0.5)
                .reply_json({"ok": True}, status=201, headers={"x": "y"})
            )
            scope.stub("GET", "/t").reply_text("pong")
            scope.stub("GET", "/s").reply_status(204)
            scope.register({"path": "/x", "respond": {"kind": "raw"}})
            stub.verify(times=1)
            requests: list[RecordedRequest] = scope.requests(stub.id)
            value: JsonValue = requests[0].body("/a")
            _ = (value, scope.base_url, stub.match_count(), stub.remove(), scope.remove_stub("id"))
            scope.verify_no_unexpected_requests()
            scope.verify_no_unmatched_stubs()
        remote.close()
        opened.close()
    try:
        MokksyClient.connect("http://localhost:1")
    except MokksyError:
        pass
