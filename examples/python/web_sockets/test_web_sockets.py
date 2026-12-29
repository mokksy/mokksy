import json
from collections.abc import Iterator

import pytest
from mokksy import MokksyClient, StreamScript
from websockets.sync.client import ClientConnection, connect


@pytest.fixture
def socket(mokksy: MokksyClient) -> Iterator[ClientConnection]:
    """Stands in for the code under test."""
    mokksy.web_socket("/chat").on_open(StreamScript().chunk({"type": "ready"})).reply_web_socket()
    with connect(mokksy.base_url.replace("http", "ws", 1) + "/chat") as client:
        yield client


def read(socket: ClientConnection) -> object:
    return json.loads(socket.recv(timeout=5))


# [CLIENT-84, CLIENT-87]
def test_reply(mokksy: MokksyClient, socket: ClientConnection) -> None:
    # snips-start: websockets_reply
    # mokksy.web_socket("/chat") is already registered with an `open` message
    pings = (
        mokksy.web_socket_message("/chat")
        .match_equals("/type", "ping")
        .reply_messages(StreamScript().chunk({"type": "pong"}))
    )

    assert read(socket) == {"type": "ready"}
    socket.send('{"type": "ping"}')  # your code
    assert read(socket) == {"type": "pong"}

    pings.verify(times=1)
    mokksy.verify_no_unexpected_messages()
    # snips-end: websockets_reply


# [CLIENT-85]
def test_drive(mokksy: MokksyClient, socket: ClientConnection) -> None:
    assert read(socket) == {"type": "ready"}
    socket.send('{"type": "subscribe", "topic": "prices"}')

    # snips-start: websockets_drive
    connection = mokksy.await_web_socket("/chat", 5)
    subscribe = connection.await_message()
    assert subscribe.body("/topic") == "prices"

    connection.send({"price": 42})
    assert read(socket) == {"price": 42}  # your code received it

    connection.close(1001, "going away")
    # snips-end: websockets_drive
