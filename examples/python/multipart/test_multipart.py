import httpx
from mokksy import Match, MokksyScope


# [SRV-52]
# snips-start: multipart_upload
def test_upload(mokksy: MokksyScope) -> None:
    (
        mokksy.post("/upload")
        .body("/description", "Mokksy upload")
        .body("/avatar/filename", "photo.bin")
        .body("/avatar/contentType", "application/octet-stream")
        .body("/avatar/text", "expected")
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
def test_multipart_only(mokksy: MokksyScope) -> None:
    (
        mokksy.post("/multipart-only")
        .body("header:content-type", Match.contains("multipart/form-data"))
        .body("/key", "value")
        .reply_text("multipart-only-ok")
    )
    url = f"{mokksy.base_url}/multipart-only"

    assert httpx.post(url, files={"key": (None, "value")}).text == "multipart-only-ok"
    assert httpx.post(url, data={"key": "value"}).status_code == 404
# snips-end: multipart_encoding


# [SRV-52, SRV-138]
# snips-start: multipart_mixed
def test_multipart_mixed(mokksy: MokksyScope) -> None:
    (
        mokksy.post("/multipart-mixed")
        .body("header:content-type", Match.contains("multipart/mixed"))
        .body("/metadata/contentType", "application/json")
        .body("/metadata/text", Match.contains("Ktor logo"))
        .body("/image/contentType", "image/png")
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
