import httpx
from mokksy import MokksyScope, StreamScript


# [CLIENT-60, SRV-75]
# snips-start: streaming_sse
def test_sse(mokksy: MokksyScope) -> None:
    mokksy.stream("/sse").reply_script(StreamScript().send("One", delay=0.2).send("Two", delay=0.05))

    response = httpx.post(f"{mokksy.base_url}/sse")

    assert response.headers["content-type"].startswith("text/event-stream")
    assert "data: One" in response.text
    assert "data: Two" in response.text
# snips-end: streaming_sse


# [CLIENT-61, CLIENT-63]
# snips-start: streaming_live
def test_long_lived(mokksy: MokksyScope) -> None:
    mokksy.stream("/sse-ll").reply_live()

    with httpx.stream("POST", f"{mokksy.base_url}/sse-ll") as response:
        # the stream stays open until the test closes it
        live = mokksy.await_live_stream("/sse-ll", 5)
        live.send("heartbeat")
        live.close()

        assert "data: heartbeat" in response.read().decode()
# snips-end: streaming_live


# [SRV-76]
# snips-start: streaming_raw
def test_raw_stream(mokksy: MokksyScope) -> None:
    mokksy.stream("/download").framing("raw").reply_script(
        StreamScript().send("part-1\n").send("part-2\n", delay=0.05),
    )

    assert httpx.post(f"{mokksy.base_url}/download").text == "part-1\npart-2\n"
# snips-end: streaming_raw
