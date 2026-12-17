from typing import Any

from raw_http import post, unique

from mokksy import MokksyClient


def gemini_body(**extra: Any) -> dict[str, Any]:
    return {"contents": [{"role": "user", "parts": [{"text": "hi"}]}], **extra}


def test_gemini_generate_text_and_matchers(mokksy: MokksyClient) -> None:
    # [PY-40, CLIENT-27, CLIENT-36, CLIENT-29]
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
    candidate = post(mokksy, f"/v1beta/models/{model}:generateContent", body).json()["candidates"][0]
    assert candidate["content"]["parts"][0]["text"] == "ahoy"
    assert candidate["finishReason"] == "MAX_TOKENS"
    wrong = gemini_body(generationConfig={**config, "seed": 8}, systemInstruction={"parts": [{"text": "a pirate"}]})
    assert post(mokksy, f"/v1beta/models/{model}:generateContent", wrong).status_code == 404
    stub.verify(times=1)


def test_gemini_api_version_override(mokksy: MokksyClient) -> None:
    # [PY-40, CLIENT-27, CLIENT-29]
    model = unique("gemini")
    stub = mokksy.gemini.generate(model, api_version="v1").reply_text("v1")
    assert post(mokksy, f"/v1/models/{model}:generateContent", gemini_body()).status_code == 200
    assert post(mokksy, f"/v1beta/models/{model}:generateContent", gemini_body()).status_code == 404
    stub.verify(times=1)


def test_gemini_reply_error_answers_generate_content(mokksy: MokksyClient) -> None:
    # [CLIENT-23, CLIENT-36, PY-40, CLIENT-29]
    model = unique("gemini")
    mokksy.gemini.generate(model).reply_text("fine")
    mokksy.gemini.generate(model).reply_error(500, '{"error":{"code":500}}')
    r = post(mokksy, f"/v1beta/models/{model}:generateContent", gemini_body())
    assert (r.status_code, r.json()) == (500, {"error": {"code": 500}})
