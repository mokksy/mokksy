# snips-start: quickstart_python
import httpx
from mokksy import MokksyServer

with MokksyServer.start() as mokksy:
    stub = mokksy.stub("GET", "/accounts/42").reply_json({"id": "42", "status": "active"})

    response = httpx.get(f"{mokksy.base_url}/accounts/42")
    assert response.status_code == 200
    assert response.json() == {"id": "42", "status": "active"}
    stub.verify(times=1)
# snips-end: quickstart_python
