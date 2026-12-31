# snips-start: python_home_simple_post
import httpx
from mokksy import Mokksy

with Mokksy.start() as mokksy:
    mokksy.post("/items").body("/name", "widget").reply_json(
        {"id": "42"}, status=201, headers={"Location": "/items/42"},
    )
    response = httpx.post(f"{mokksy.base_url}/items", json={"name": "widget"})
    assert response.status_code == 201
    assert response.json() == {"id": "42"}
# snips-end: python_home_simple_post
