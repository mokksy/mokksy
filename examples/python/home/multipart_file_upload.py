# snips-start: python_home_multipart_file_upload
import httpx
from mokksy import MokksyServer

with MokksyServer.start() as mokksy:
    stub = (
        mokksy.stub("POST", "/upload")
        .match_equals("/description", "Mokksy upload")
        .match_equals("/avatar/filename", "photo.bin")
        .reply_text("file-upload-ok")
    )
    response = httpx.post(
        f"{mokksy.base_url}/upload",
        data={"description": "Mokksy upload"},
        files={"avatar": ("photo.bin", b"expected", "application/octet-stream")},
    )
    assert response.text == "file-upload-ok"
    stub.verify(times=1)
# snips-end: python_home_multipart_file_upload
