from typing import Any

import httpx
from mokksy import MokksyScope, SafetyRating, ToolCall

MODEL = "gemini-2.0-flash"
QUESTION: dict[str, Any] = {"contents": [{"role": "user", "parts": [{"text": "Weather in Tallinn?"}]}]}


def post(mokksy: MokksyScope, path: str, body: dict[str, Any]) -> Any:
    return httpx.post(f"{mokksy.base_url}{path}", json=body).json()


# [GEMINI-4, GEMINI-10]
# snips-start: gemini_function_calling
def test_function_calling(mokksy: MokksyScope) -> None:
    mokksy.gemini.generate_content().model(MODEL).reply(tool_call=ToolCall("get_weather", {"city": "Tallinn"}))
    # wins once the history holds the result of the function
    mokksy.gemini.generate_content().model(MODEL).tool_result("get_weather").reply_text("It is sunny.")

    call = post(mokksy, f"/v1/models/{MODEL}:generateContent", QUESTION)
    result = {"functionResponse": {"name": "get_weather", "response": {"sky": "sunny"}}}
    history = [*QUESTION["contents"], call["candidates"][0]["content"], {"role": "user", "parts": [result]}]
    answer = post(mokksy, f"/v1/models/{MODEL}:generateContent", {"contents": history})

    assert call["candidates"][0]["content"]["parts"][0]["functionCall"]["name"] == "get_weather"
    assert answer["candidates"][0]["content"]["parts"][0]["text"] == "It is sunny."
# snips-end: gemini_function_calling


# [GEMINI-7, GEMINI-10]
# snips-start: gemini_blocked
def test_blocked_prompt_and_token_count(mokksy: MokksyScope) -> None:
    rating = SafetyRating("HARM_CATEGORY_HARASSMENT", "HIGH")
    mokksy.gemini.generate_content().model(MODEL).reply(block_reason="SAFETY", safety_rating=rating)
    mokksy.gemini.count_tokens().model(MODEL).reply(1234)

    blocked = post(mokksy, f"/v1/models/{MODEL}:generateContent", QUESTION)
    count = post(mokksy, f"/v1/models/{MODEL}:countTokens", QUESTION)

    assert "candidates" not in blocked
    assert blocked["promptFeedback"]["blockReason"] == "SAFETY"
    assert count["totalTokens"] == 1234
# snips-end: gemini_blocked


# [GEMINI-2, GEMINI-9, GEMINI-11]
# snips-start: gemini_embeddings
def test_embeddings_on_vertex_ai(mokksy: MokksyScope) -> None:
    vertex = mokksy.gemini.vertex("my-project", "us-central1")
    vertex.embed_content().model("gemini-embedding-001").task_type("RETRIEVAL_QUERY").reply_embeddings([0.25, 0.5])

    project = "/v1beta1/projects/my-project/locations/us-central1/publishers/google"
    response = post(
        mokksy,
        f"{project}/models/gemini-embedding-001:embedContent",
        {"content": {"parts": [{"text": "Tallinn"}]}, "embedContentConfig": {"taskType": "RETRIEVAL_QUERY"}},
    )

    assert response["embedding"]["values"] == [0.25, 0.5]
# snips-end: gemini_embeddings
