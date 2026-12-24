# snips-start: clients_first_python
from mokksy import MokksyServer

with MokksyServer.start() as mokksy:
    mokksy.openai.chat().model("gpt-6-luna").user_message_contains("hello").reply_text("Hi there")

    # Point the OpenAI SDK at f"{mokksy.base_url}/v1" and run your code.

    mokksy.verify_no_unexpected_requests()
# snips-end: clients_first_python
