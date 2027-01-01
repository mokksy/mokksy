# [SRV-80]
import httpx
from mokksy import MokksyScope


# snips-start: blog_routing
def suggest_billing(mokksy: MokksyScope) -> None:
    (
        mokksy.openai.chat().model("support-routing-test")
        .user_message_contains("I was charged twice.")
        .reply_text('{"queue":"billing"}')
    )
# snips-end: blog_routing


def test_suggests_a_queue_for_a_billing_ticket(mokksy: MokksyScope) -> None:
    suggest_billing(mokksy)

    response = httpx.post(
        f"{mokksy.base_url}/v1/chat/completions",
        json={"model": "support-routing-test", "messages": [{"role": "user", "content": "I was charged twice."}]},
    )

    assert response.json()["choices"][0]["message"]["content"] == '{"queue":"billing"}'
