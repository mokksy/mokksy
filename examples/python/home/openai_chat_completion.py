# snips-start: python_home_openai_chat_completion
from mokksy import MokksyServer
from openai import OpenAI

with MokksyServer.start() as mokksy:
    model = "gpt-6-luna"
    mokksy.openai.chat().model(model).user_message_contains("say 'Hello!'").reply_text("Hello!")

    with OpenAI(api_key="test-key", base_url=f"{mokksy.base_url}/v1") as client:
        result = client.chat.completions.create(
            model=model,
            messages=[{"role": "user", "content": "Just say 'Hello!'"}],
        )
        assert result.choices[0].message.content == "Hello!"
# snips-end: python_home_openai_chat_completion
