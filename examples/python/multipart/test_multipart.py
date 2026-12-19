import httpx
from mokksy import MokksyClient


# [SRV-52]
# snips-start: multipart_upload
def test_upload(mokksy: MokksyClient) -> None:
    (
        mokksy.stub("POST", "/upload")
        .match_equals("/description", "Mokksy upload")
        .match_equals("/avatar/filename", "photo.bin")
        .match_equals("/avatar/contentType", "application/octet-stream")
        .match_equals("/avatar/text", "expected")
        .reply_text("file-upload-ok")
    )

    response = httpx.post(
        f"{mokksy.base_url}/upload",
        data={"description": "Mokksy upload"},
        files={"avatar": ("photo.bin", b"expected", "application/octet-stream")},
    )

    assert response.text == "file-upload-ok"
# snips-end: multipart_upload


# [SRV-52, SRV-138]
# snips-start: multipart_encoding
def test_multipart_only(mokksy: MokksyClient) -> None:
    (
        mokksy.stub("POST", "/multipart-only")
        .match_contains("header:content-type", "multipart/form-data")
        .match_equals("/key", "value")
        .reply_text("multipart-only-ok")
    )
    url = f"{mokksy.base_url}/multipart-only"

    assert httpx.post(url, files={"key": (None, "value")}).text == "multipart-only-ok"
    assert httpx.post(url, data={"key": "value"}).status_code == 404
# snips-end: multipart_encoding


# [SRV-52, SRV-138]
# snips-start: multipart_mixed
def test_multipart_mixed(mokksy: MokksyClient) -> None:
    (
        mokksy.stub("POST", "/multipart-mixed")
        .match_contains("header:content-type", "multipart/mixed")
        .match_equals("/metadata/contentType", "application/json")
        .match_contains("/metadata/text", "Ktor logo")
        .match_equals("/image/contentType", "image/png")
        .reply_text("multipart-mixed-ok")
    )
    body = (
        b'--b\r\nContent-Disposition: form-data; name="metadata"\r\nContent-Type: application/json\r\n\r\n'
        b'{"title":"Ktor logo"}\r\n'
        b'--b\r\nContent-Disposition: form-data; name="image"\r\nContent-Type: image/png\r\n\r\n'
        b"png-bytes\r\n--b--\r\n"
    )

    response = httpx.post(
        f"{mokksy.base_url}/multipart-mixed",
        content=body,
        headers={"Content-Type": "multipart/mixed; boundary=b"},
    )

    assert response.text == "multipart-mixed-ok"
# snips-end: multipart_mixed
