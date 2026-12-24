from typing import Any

import pytest
from raw_http import post, unique

from mokksy import MokksyClient, MokksyError


def gemini_body(**extra: Any) -> dict[str, Any]:
    return {"contents": [{"role": "user", "parts": [{"text": "hi"}]}], **extra}


def test_gemini_generate_text_and_matchers(mokksy: MokksyClient) -> None:
    # [PY-40, CLIENT-27, CLIENT-36, GEMINI-1]
    model = unique("gemini")
    stub = (
        mokksy.gemini.generate(model)
        .temperature(0.5)
        .top_p(0.9)
        .top_k(40)
        .seed(7)
        .max_output_tokens(32)
        .system_message_contains("pirate")
        .user_message_contains("hi")
        .finish_reason("MAX_TOKENS")
        .reply_text("ahoy")
    )
    config = {"temperature": 0.5, "topP": 0.9, "topK": 40.0000001, "seed": 7, "maxOutputTokens": 32}
    body = gemini_body(generationConfig=config, systemInstruction={"parts": [{"text": "a pirate"}]})
    candidate = post(mokksy, f"/v1/models/{model}:generateContent", body).json()["candidates"][0]
    assert candidate["content"]["parts"][0]["text"] == "ahoy"
    assert candidate["finishReason"] == "MAX_TOKENS"
    wrong = gemini_body(generationConfig={**config, "seed": 8}, systemInstruction={"parts": [{"text": "a pirate"}]})
    assert post(mokksy, f"/v1/models/{model}:generateContent", wrong).status_code == 404
    stub.verify(times=1)


def test_gemini_api_version_override(mokksy: MokksyClient) -> None:
    # [PY-40, CLIENT-27, GEMINI-1]
    model = unique("gemini")
    stub = mokksy.gemini.generate(model, api_version="v1beta").reply_text("v1beta")
    assert post(mokksy, f"/v1beta/models/{model}:generateContent", gemini_body()).status_code == 200
    assert post(mokksy, f"/v1/models/{model}:generateContent", gemini_body()).status_code == 404
    stub.verify(times=1)


def test_gemini_reply_error_answers_generate_content(mokksy: MokksyClient) -> None:
    # [CLIENT-23, CLIENT-36, PY-40, GEMINI-1]
    model = unique("gemini")
    mokksy.gemini.generate(model).reply_text("fine")
    mokksy.gemini.generate(model).reply_error(500, '{"error":{"code":500}}')
    r = post(mokksy, f"/v1/models/{model}:generateContent", gemini_body())
    assert (r.status_code, r.json()) == (500, {"error": {"code": 500}})


def test_one_embed_stub_answers_every_route(mokksy: MokksyClient) -> None:
    # [GEMINI-11, GEMINI-9]
    model = unique("gemini-embedding-2.0")
    mokksy.gemini.embed(model).task_type("RETRIEVAL_QUERY").reply_embeddings([1.0])

    single = post(mokksy, f"/v1/models/{model}:embedContent", {"taskType": "RETRIEVAL_QUERY"})
    batch = post(mokksy, f"/v1/models/{model}:batchEmbedContents", {"requests": [{"taskType": "RETRIEVAL_QUERY"}]})
    predict = post(mokksy, f"/v1/models/{model}:predict", {"instances": [{"task_type": "RETRIEVAL_QUERY"}]})
    other = post(mokksy, f"/v1/models/{model.replace('.', 'x')}:embedContent", {"taskType": "RETRIEVAL_QUERY"})

    assert single.json() == {"embedding": {"values": [1.0]}}
    assert batch.json() == {"embeddings": [{"values": [1.0]}]}
    assert predict.json() == {"predictions": [{"embeddings": {"values": [1.0]}}]}
    assert other.status_code == 404


def test_gemini_tool_call_and_error_on_both_routes(mokksy: MokksyClient) -> None:
    # [CLIENT-24, CLIENT-36]
    caller, broken = unique("gemini"), unique("gemini-2.0")
    mokksy.gemini.generate(caller).tool_call("get_weather", {"city": "Tallinn"}).reply_tool_calls()
    mokksy.gemini.generate(broken).reply_error(400, "{}")

    reply = post(mokksy, f"/v1/models/{caller}:generateContent", {}).json()

    assert reply["candidates"][0]["content"]["parts"] == [
        {"functionCall": {"name": "get_weather", "args": {"city": "Tallinn"}}}
    ]
    for action in ("generateContent", "streamGenerateContent"):
        assert post(mokksy, f"/v1/models/{broken}:{action}", {}).status_code == 400
        assert post(mokksy, f"/v1/models/{broken.replace('.', 'x')}:{action}", {}).status_code == 404
    with pytest.raises(MokksyError):
        mokksy.gemini.generate(caller).reply_tool_calls()
    with pytest.raises(MokksyError, match="part"):
        mokksy.gemini.generate(caller).reply_parts()


def test_gemini_embed_input_contains_reads_only_the_input_text(mokksy: MokksyClient) -> None:
    # [GEMINI-11]
    model = unique("gemini-embedding-001")
    mokksy.gemini.embed(model).input_contains("user").reply_embeddings([1.0])

    def status(action: str, body: dict[str, Any]) -> int:
        return post(mokksy, f"/v1/models/{model}:{action}", body).status_code

    def content(text: str) -> dict[str, Any]:
        return {"role": "user", "parts": [{"text": text}]}

    assert status("embedContent", {"content": content("hello")}) == 404
    assert status("embedContent", {"content": content("a user")}) == 200
    assert status("batchEmbedContents", {"requests": [{"content": content("a user")}]}) == 200
    assert status("predict", {"instances": [{"content": "a user"}]}) == 200
