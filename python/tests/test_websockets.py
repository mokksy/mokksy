import uuid
from collections.abc import Iterator
from contextlib import ExitStack
from unittest.mock import Mock

import httpx
import pytest
from websockets.exceptions import ConnectionClosed
from websockets.sync.client import ClientConnection, connect
from websockets.typing import Subprotocol

from mokksy import EventQuery, MessageEvent, Mokksy, MokksyError, MokksyScope, StreamScript, WebSocketConnection


@pytest.fixture
def path() -> str:
    return f"/ws-{uuid.uuid4()}"


@pytest.fixture
def sockets(mokksy: MokksyScope) -> Iterator[ExitStack]:
    # depends on `mokksy` so the sockets close before its scope is reset
    with ExitStack() as stack:
        yield stack


def open_socket(mokksy: MokksyScope, path: str, sockets: ExitStack, subprotocol: str | None = None) -> ClientConnection:
    return sockets.enter_context(
        connect(
            mokksy.base_url.replace("http", "ws", 1) + path,
            subprotocols=[Subprotocol(subprotocol)] if subprotocol else None,
        )
    )


def frame(socket: ClientConnection) -> str | bytes:
    return socket.recv(timeout=5)


def closed(socket: ClientConnection) -> tuple[int, str] | None:
    """The close frame the server sent; `None` if it dropped the connection without one."""
    with pytest.raises(ConnectionClosed) as failure:
        socket.recv(timeout=5)
    received = failure.value.rcvd
    return None if received is None else (received.code, received.reason)


def test_open_script_plays_text_binary_and_close(mokksy: MokksyScope, path: str, sockets: ExitStack) -> None:
    # [CLIENT-84]
    script = StreamScript().send("hello").send_bytes(b"raw").close(4001, "done")
    stub = mokksy.web_socket(path).on_open().reply(script)

    socket = open_socket(mokksy, path, sockets)

    assert frame(socket) == "hello"
    assert frame(socket) == b"raw"
    assert closed(socket) == (4001, "done")
    stub.verify(1)


def test_reply_header_is_sent_with_a_refused_handshake(mokksy: MokksyScope, path: str) -> None:
    # [CLIENT-84]
    mokksy.web_socket(path).reply_header("WWW-Authenticate", "Bearer").reply_error(401, message="no")

    response = httpx.get(mokksy.base_url + path)

    assert response.status_code == 401
    assert response.headers["www-authenticate"] == "Bearer"


def test_reply_header_chooses_the_subprotocol(mokksy: MokksyScope, path: str, sockets: ExitStack) -> None:
    # [CLIENT-84]
    mokksy.web_socket(path).reply_header("Sec-WebSocket-Protocol", "realtime").on_open().reply(StreamScript())

    socket = open_socket(mokksy, path, sockets, "realtime")

    assert socket.subprotocol == "realtime"


def test_message_stub_answers_matching_messages_once_and_is_verified(
    mokksy: MokksyScope, path: str, sockets: ExitStack
) -> None:
    # [CLIENT-84, SRV-171, SRV-176]
    mokksy.web_socket(path).on_open().reply(StreamScript())
    first = mokksy.web_socket(path).on_message().body("/type", "ping").once().reply(StreamScript().send("first"))
    rest = mokksy.web_socket(path).on_message().body("/type", "ping").reply(StreamScript().send("again").close())
    socket = open_socket(mokksy, path, sockets)

    socket.send('{"type":"ping","n":1}')
    assert frame(socket) == "first"
    socket.send('{"type":"ping","n":2}')
    assert frame(socket) == "again"
    assert closed(socket) == (1005, "")

    first.verify(1)
    rest.await_requests(1)
    assert [r.body("/n") for r in rest.requests()] == [2]


def test_verification_failure_lists_the_messages_that_came_close(
    mokksy: MokksyScope, path: str, sockets: ExitStack
) -> None:
    # [CLIENT-34, SRV-143]
    realtime = mokksy.web_socket(path).on_open().reply(StreamScript())
    stub = mokksy.web_socket(path).on_message().body_contains("ping").reply(StreamScript().send("pong"))
    socket = open_socket(mokksy, path, sockets)

    socket.send("pang")
    realtime.await_connection(5).await_message()

    with pytest.raises(AssertionError, match=r"(?s)Unmatched requests that came closest.*ping"):
        stub.verify(1)


def test_unexpected_messages_fail_verification(mokksy: MokksyScope, path: str, sockets: ExitStack) -> None:
    # [CLIENT-87]
    realtime = mokksy.web_socket(path).on_open().reply(StreamScript())
    mokksy.web_socket(path).on_message().body_contains("ping").reply(StreamScript().send("pong"))
    socket = open_socket(mokksy, path, sockets)
    connection = realtime.await_connection(5)
    socket.send("ping")
    connection.await_message()
    mokksy.verify_no_unexpected_messages()

    socket.send("surprise")
    connection.await_message()

    with pytest.raises(AssertionError, match=r"(?s)Unexpected messages.*surprise.*ping"):
        mokksy.verify_no_unexpected_messages()


def test_connection_sends_and_awaits_messages_in_order(mokksy: MokksyScope, path: str, sockets: ExitStack) -> None:
    # [CLIENT-80, CLIENT-85, CLIENT-86]
    realtime = mokksy.web_socket(path).on_open().reply(StreamScript())
    socket = open_socket(mokksy, path, sockets)
    socket.send('{"n":1}')
    socket.send(bytes([0, 255]))
    connection = realtime.await_connection(5)

    text = connection.await_message(5)
    assert text.body("/n") == 1
    assert text.binary is False
    binary = connection.await_message_event()
    assert binary.body_bytes() == bytes([0, 255])
    assert binary.binary is True
    # the handshake request and `open` have no frame
    assert [e.binary for e in mokksy.events(EventQuery.any())] == [None, None, False, True]
    with pytest.raises(AssertionError, match=f"received on {connection.id}") as failure:
        connection.await_message(0.1)
    assert f"exchange=#{binary.exchange} stream={connection.id}" in str(failure.value)

    connection.send("hi").send_bytes(b"raw").close(4002, "bye")
    assert frame(socket) == "hi"
    assert frame(socket) == b"raw"
    assert closed(socket) == (4002, "bye")
    with pytest.raises(MokksyError, match="Stream command rejected"):
        connection.send("late")


def test_each_open_connection_is_handed_out_once_oldest_first(
    mokksy: MokksyScope, path: str, sockets: ExitStack
) -> None:
    # [CLIENT-85]
    realtime = mokksy.web_socket(path).on_open().reply(StreamScript())
    older = open_socket(mokksy, path, sockets)
    newer = open_socket(mokksy, path, sockets)
    older.send('"older"')
    newer.send('"newer"')

    first = realtime.await_connection(5)
    second = realtime.await_connection(5)

    assert first.await_message().body() == "older"
    assert second.await_message().body() == "newer"
    with pytest.raises(MokksyError, match="No connection of stub"):
        realtime.await_connection(0.1)


def test_connection_closes_without_a_code_or_aborts_without_a_close_frame(
    mokksy: MokksyScope, path: str, sockets: ExitStack
) -> None:
    # [CLIENT-85]
    realtime = mokksy.web_socket(path).on_open().reply(StreamScript())

    socket = open_socket(mokksy, path, sockets)
    realtime.await_connection(5).close()
    assert closed(socket) == (1005, "")

    socket = open_socket(mokksy, path, sockets)
    realtime.await_connection(5).abort()
    assert closed(socket) is None


def test_awaiting_a_connection_ignores_other_stubs_and_times_out(mokksy: MokksyScope, path: str) -> None:
    # [CLIENT-85, CLIENT-62]
    stream = mokksy.stream(path).reply_live()
    realtime = mokksy.web_socket(path).on_open().reply(StreamScript())
    with httpx.Client() as http, http.stream("POST", mokksy.base_url + path) as response:
        live = stream.await_connection(5)

        with pytest.raises(MokksyError, match=f"No connection of stub {realtime.id}"):
            realtime.await_connection(0.2)

        live.close()
        response.read()


def test_http_only_features_fail(mokksy_server: Mokksy, path: str) -> None:
    # [CLIENT-84]
    error = StreamScript().error("boom")

    with pytest.raises(MokksyError, match="no WebSocket form"):
        mokksy_server.web_socket(path).on_open().reply(error)
    with pytest.raises(MokksyError, match="no WebSocket form"):
        mokksy_server.web_socket(path).on_message().reply(error)
    assert not hasattr(mokksy_server.web_socket(path).on_message(), "reply_error")


def test_await_message_rejects_a_chunk_without_a_websocket_handshake() -> None:
    # [CLIENT-85, CLIENT-89]
    chunk = Mock(spec=MessageEvent, seq=2, handshake=None)
    admin = Mock()
    admin.await_event.return_value = chunk
    connection = WebSocketConnection(admin, "websocket")

    with pytest.raises(MokksyError, match="The server returned a message without a WebSocket handshake for websocket"):
        connection.await_message()
