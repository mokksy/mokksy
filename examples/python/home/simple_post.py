# snips-start: python_home_simple_post
import httpx
from mokksy import MokksyServer

with MokksyServer.start() as mokksy:
    mokksy.stub("POST", "/items").match_equals("/name", "widget").reply_json(
        {"id": "42"}, status=201, headers={"Location": "/items/42"},
    )
    response = httpx.post(f"{mokksy.base_url}/items", json={"name": "widget"})
    assert response.status_code == 201
    assert response.json() == {"id": "42"}
# snips-end: python_home_simple_post
