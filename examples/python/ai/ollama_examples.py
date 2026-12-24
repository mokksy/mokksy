"""Snippets of the Ollama page, run top to bottom by its test."""

from mokksy import MokksyServer

mokksy = MokksyServer.start()

# snips-start: python_ollama_chat
mokksy.ollama.chat().model("llama3").user_message_contains("say hello").reply_text("Hello!")
# snips-end: python_ollama_chat

# snips-start: python_ollama_generate
mokksy.ollama.generate().model("llama3").prompt_contains("sky").reply_text("Blue")
# snips-end: python_ollama_generate

# snips-start: python_ollama_stream
(
    mokksy.ollama.chat()
    .match_equals("/stream", True)
    .user_message_contains("count")
    .delay_between_chunks(0.05)
    .reply_stream(["One", ", two", ", three"])
)
# snips-end: python_ollama_stream

# snips-start: python_ollama_embeddings
mokksy.ollama.embed().model("all-minilm").reply_embeddings([0.1, 0.2])
# snips-end: python_ollama_embeddings

mokksy.close()
