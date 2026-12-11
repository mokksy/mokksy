# AI-Mocks provider contracts

The Java and Kotlin clients register provider stubs on the same Mokksy server. Generic HTTP behavior is defined in [the client contract](clients.md).

## Client API

- **CLIENT-20** MUST — Provide builders for OpenAI Chat Completions, Responses, embeddings and moderation, Anthropic Messages, Gemini generate and stream, Ollama chat, generate and embed, A2A and MCP.
- **CLIENT-27** MUST — Group provider builders by provider: `openai()` (`chat`, `responses`, `embeddings`, `moderation`), `anthropic()` (`messages`), `gemini()` (`generate`, `stream`) and `ollama()` (`chat`, `generate`, `embed`). Each provider's builders live in their own package.
- **CLIENT-28** MUST — Give each endpoint a builder type that offers only the matchers and replies that endpoint accepts. For example, `ollama().embed()` has `replyEmbeddings` but no `replyText`, and `ollama().generate()` has `promptContains` but no `userMessageContains`.
- **CLIENT-24** MUST — OpenAI Chat and Anthropic Messages support `toolCall` followed by `replyToolCalls` for tool calls without text. Calling `replyToolCalls` with no configured calls throws `IllegalStateException`. Ollama chat accepts native tool-call JSON.
- **CLIENT-25** MUST — `agentCard` serves the card on `GET <prefix>/.well-known/agent-card.json`.

Both clients expose `gemini().generate(path)` and `gemini().stream(path)`; Kotlin adds the `gemini().generateContent { }` request DSLs. Both clients take JSON for low-level MCP and A2A results. Kotlin also exposes the typed A2A builders in [the Kotlin specification](kotlin-client.md).

## Wire formats

- **SRV-80** MUST — Encode `openai.chat` and `openai.chat.stream` in the OpenAI Chat Completions format; a stream ends with `[DONE]`.
- **SRV-81** MUST — Include a usage chunk in an OpenAI stream when the request sets `stream_options.include_usage`.
- **SRV-82** MUST — Encode `openai.responses`, `openai.embeddings` and `openai.moderation` in the matching OpenAI formats.
- **SRV-83** MUST — Reject an unknown moderation category.
- **SRV-84** MUST — Encode `anthropic.messages` and `anthropic.messages.stream` in the Anthropic Messages format.
- **SRV-85** MUST — Accept `toolCalls` (`name`, optional `arguments` object and `id`) on OpenAI chat and Anthropic kinds, and default the finish reason to `tool_calls` or `tool_use`.
- **SRV-86** MUST — Encode Ollama chat, generate and embed replies as JSON. Chat and generate also support NDJSON streaming.
- **SRV-87** MUST — Encode `gemini.generate` as JSON and `gemini.generate.stream` as SSE that ends with an empty-text chunk.
- **SRV-88** MUST — Echo the request `id` in `mcp.*` and `a2a.*` JSON-RPC replies; `a2a.*` may pin another `id`.
- **SRV-89** MUST — Send `a2a.stream` events without the JSON-RPC envelope when `bare` is true.
