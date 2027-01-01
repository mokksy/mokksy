# [SRV-80]
# snips-start: blog_shipment
import json
from collections.abc import Callable

from mokksy import MokksyScope, ToolCall
from openai import OpenAI
from openai.types.chat import ChatCompletionFunctionToolParam, ChatCompletionUserMessageParam

LOOKUP_ORDER: ChatCompletionFunctionToolParam = {
    "type": "function",
    "function": {
        "name": "lookup_order",
        "description": "Look up a shipment by order ID",
        "parameters": {
            "type": "object",
            "properties": {"orderId": {"type": "string"}},
            "required": ["orderId"],
            "additionalProperties": False,
        },
    },
}


def answer_shipment(client: OpenAI, model: str, lookup: Callable[[str], dict[str, str]]) -> str | None:
    user: ChatCompletionUserMessageParam = {"role": "user", "content": "Where is order A-42?"}
    first = client.chat.completions.create(model=model, messages=[user], tools=[LOOKUP_ORDER])
    choice = first.choices[0]
    calls = choice.message.tool_calls or []
    if choice.finish_reason != "tool_calls" or len(calls) != 1:
        raise RuntimeError("Expected one shipment lookup")

    call = calls[0]
    if call.type != "function" or call.function.name != "lookup_order":
        raise RuntimeError("Unexpected tool")
    order_id = json.loads(call.function.arguments).get("orderId")
    if not isinstance(order_id, str):
        raise RuntimeError("Invalid order ID")

    result = client.chat.completions.create(
        model=model,
        messages=[
            user,
            {
                "role": "assistant",
                "tool_calls": [
                    {
                        "id": call.id,
                        "type": "function",
                        "function": {"name": call.function.name, "arguments": call.function.arguments},
                    }
                ],
            },
            {"role": "tool", "tool_call_id": call.id, "content": json.dumps(lookup(order_id))},
        ],
    )
    return result.choices[0].message.content
# snips-end: blog_shipment


# snips-start: blog_shipment_test
def test_looks_up_the_requested_order(mokksy: MokksyScope) -> None:
    client = OpenAI(base_url=f"{mokksy.base_url}/v1", api_key="test-key", max_retries=0, timeout=5)
    model = "shipment-test"
    first = (
        mokksy.openai.chat().model(model).user_message_contains("A-42")
        .once()
        .reply(tool_call=ToolCall("lookup_order", {"orderId": "A-42"}, "call-shipment"))
    )
    follow_up = (
        mokksy.openai.chat().model(model).tool_result_contains("out for delivery")
        .reply_text("Order A-42 is out for delivery.")
    )
    looked_up: list[str] = []

    def lookup(order_id: str) -> dict[str, str]:
        looked_up.append(order_id)
        return {"status": "out for delivery"}

    assert answer_shipment(client, model, lookup) == "Order A-42 is out for delivery."
    assert looked_up == ["A-42"]
    first.verify(times=1)
    follow_up.verify(times=1)
    [initial] = first.requests()
    assert initial.body("/tools/0/function/name") == "lookup_order"
    [request] = follow_up.requests()
    assert request.body("/messages/1/tool_calls/0/id") == "call-shipment"
    assert request.body("/messages/2") == {
        "role": "tool", "tool_call_id": "call-shipment", "content": '{"status": "out for delivery"}',
    }
# snips-end: blog_shipment_test
