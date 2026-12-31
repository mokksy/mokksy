import json

from raw_http import chat_body, post, unique

from mokksy import MokksyScope


def test_ollama_chat_matchers_and_error_priority(mokksy: MokksyScope) -> None:
    # [CLIENT-36, CLIENT-23]
    model = unique("llama")
    stub = (
        mokksy.ollama.chat()
        .model(model)
        .temperature(0.7)
        .top_p(0.9)
        .top_k(40)
        .seed(1)
        .max_output_tokens(20)
        .user_message_contains("hello")
        .system_message_contains("terse")
        .reply_text("hey")
    )
    options = {"temperature": 0.699999988, "top_p": 0.9, "top_k": 40, "seed": 1, "num_predict": 20}
    body = {
        "model": model,
        "stream": False,
        "options": options,
        "messages": [{"role": "system", "content": "be terse"}, {"role": "user", "content": "hello"}],
    }
    assert post(mokksy, "/api/chat", body).json()["message"]["content"] == "hey"
    assert post(mokksy, "/api/chat", {**body, "options": {**options, "top_k": 41}}).status_code == 404
    stub.verify(times=1)

    other = unique("llama")
    mokksy.ollama.chat().model(other).reply_text("t")
    mokksy.ollama.chat().model(other).reply_error(500, message="bad")
    for extra in ({}, {"stream": False}, {"stream": True}):
        assert post(mokksy, "/api/chat", chat_body(other, **extra)).status_code == 500


def test_ollama_generate(mokksy: MokksyScope) -> None:
    # [CLIENT-36, PY-40]
    model = unique("llama")
    buffered = mokksy.ollama.generate().model(model).prompt_contains("sky").system_contains("poet").reply_text("blue")
    streamed = (
        mokksy.ollama.generate().model(model).prompt_contains("sky").system_contains("poet").reply_stream(["bl", "ue"])
    )
    body = {"model": model, "prompt": "the sky", "system": "poet"}

    assert post(mokksy, "/api/generate", {**body, "stream": False}).json()["response"] == "blue"
    lines = [json.loads(line) for line in post(mokksy, "/api/generate", body).text.splitlines()]
    assert lines[-1]["done"] is True
    assert len(lines) >= 3
    for wrong in ({"system": "chef"}, {"prompt": "the sea"}):
        assert post(mokksy, "/api/generate", {**body, **wrong, "stream": False}).status_code == 404
    buffered.verify(times=1)
    streamed.verify(times=1)


def test_ollama_matches_tool_results(mokksy: MokksyScope) -> None:
    # [CLIENT-67]
    model = unique("llama")
    stub = mokksy.ollama.chat().model(model).tool_result("get_weather").tool_result_contains("sunny").reply_text("ok")

    def status(name: str) -> int:
        message = {"role": "tool", "tool_name": name, "content": "sunny"}
        return post(mokksy, "/api/chat", {"model": model, "stream": False, "messages": [message]}).status_code

    assert status("get_time") == 404
    assert status("get_weather") == 200
    stub.verify(times=1)
