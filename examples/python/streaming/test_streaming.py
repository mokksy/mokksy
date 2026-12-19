import httpx
from mokksy import MokksyClient, StreamScript


# [CLIENT-60, SRV-75]
# snips-start: streaming_sse
def test_sse(mokksy: MokksyClient) -> None:
    mokksy.stream("/sse").reply_script(StreamScript().chunk("One", delay=0.2).chunk("Two", delay=0.05))

    response = httpx.post(f"{mokksy.base_url}/sse")

    assert response.headers["content-type"].startswith("text/event-stream")
    assert "data: One" in response.text
    assert "data: Two" in response.text
# snips-end: streaming_sse


# [CLIENT-61, CLIENT-63]
# snips-start: streaming_live
def test_long_lived(mokksy: MokksyClient) -> None:
    mokksy.stream("/sse-ll").reply_live()

    with httpx.stream("POST", f"{mokksy.base_url}/sse-ll") as response:
        # the stream stays open until the test closes it
        live = mokksy.await_live_stream("/sse-ll", 5)
        live.chunk("heartbeat")
        live.close()

        assert "data: heartbeat" in response.read().decode()
# snips-end: streaming_live


# [SRV-76]
# snips-start: streaming_raw
def test_raw_stream(mokksy: MokksyClient) -> None:
    mokksy.stream("/download").framing("raw").reply_script(
        StreamScript().chunk("part-1\n").chunk("part-2\n", delay=0.05),
    )

    assert httpx.post(f"{mokksy.base_url}/download").text == "part-1\npart-2\n"
# snips-end: streaming_raw
