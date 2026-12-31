# snips-start: python_home_failure_simulation
import httpx
from mokksy import Mokksy

with Mokksy.start() as mokksy:
    mokksy.post("/payments").reply_json(
        {"error": "rate_limited"}, status=429, headers={"Retry-After": "30"},
    )
    response = httpx.post(f"{mokksy.base_url}/payments")
    assert response.status_code == 429
    assert response.headers["Retry-After"] == "30"
# snips-end: python_home_failure_simulation
