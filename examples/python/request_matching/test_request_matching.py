import httpx
from mokksy import MokksyClient


# [SRV-46, SRV-60]
# snips-start: request_matching_specificity
def test_specificity(mokksy: MokksyClient) -> None:
    # Generic: matches any POST to /users
    mokksy.stub("POST", "/users").reply_text("any user")
    # Specific: matches only requests whose body contains "admin"
    mokksy.stub("POST", "/users").body_contains("admin").reply_text("admin user")

    assert httpx.post(f"{mokksy.base_url}/users", content="admin").text == "admin user"
    assert httpx.post(f"{mokksy.base_url}/users", content="regular").text == "any user"
# snips-end: request_matching_specificity


# [SRV-60]
# snips-start: request_matching_priority
def test_priority(mokksy: MokksyClient) -> None:
    # Fallback: any "gpt" model, with a lower priority
    mokksy.register({
        "method": "POST",
        "path": "/v1/chat/completions",
        "priority": -1,
        "match": [{"path": "/model", "contains": "gpt"}],
        "respond": {"kind": "raw", "status": 400, "body": {"error": "unsupported model"}},
    })
    # Specific: the default priority is 0
    mokksy.stub("POST", "/v1/chat/completions").match_equals("/model", "gpt-6.2-sol").reply_text("gpt-6.2-sol reply")

    url = f"{mokksy.base_url}/v1/chat/completions"
    assert httpx.post(url, json={"model": "gpt-6.2-sol"}).status_code == 200
    assert httpx.post(url, json={"model": "gpt-6-luna"}).status_code == 400
# snips-end: request_matching_priority
