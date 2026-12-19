# AI-Mocks provider contracts

The Java, Kotlin, TypeScript and Python clients register provider stubs on the same Mokksy server. Generic HTTP behavior is defined in [the client contract](clients.md), and Gemini in [its own contract](gemini.md).

## Client API

- **CLIENT-20** MUST — Provide A2A (`a2a(path)`, `agentCard`) and MCP (`mcp(path)`) builders alongside the provider groups in CLIENT-27.
- **CLIENT-27** MUST — Group provider builders by provider: `openai()` (`chat`, `responses`, `embeddings`, `moderation`), `anthropic()` (`messages`), `gemini()` (GEMINI-1, GEMINI-11) and `ollama()` (`chat`, `generate`, `embed`). Each provider's builders live in their own package.
- ~~**CLIENT-29** MUST — Every client stubs Gemini by model: `gemini(model, apiVersion = "v1")` in TypeScript, `gemini.generate(model, *, api_version="v1")` in Python and `gemini().model(model, apiVersion = "v1")` in Java and Kotlin. The stub serves the official routes `/{apiVersion}/models/{model}:generateContent` (`replyText`, function calls, `replyError`) and `/{apiVersion}/models/{model}:streamGenerateContent` (`replyStream`), and replies with `model` as the model version unless set. Java and Kotlin also keep `gemini().generate(path)` and `gemini().stream(path)` for a concrete route such as `GeminiStub.vertexPath(...)`.~~ Retired: moved to GEMINI-1 in [the Gemini contract](gemini.md).
- **CLIENT-28** MUST — Give each endpoint a builder type that offers only the matchers and replies that endpoint accepts. For example, `ollama().embed()` has `replyEmbeddings` but no `replyText`, and `ollama().generate()` has `promptContains` but no `userMessageContains`. (manual)
- **CLIENT-24** MUST — OpenAI Chat, Anthropic Messages and the Gemini model builders support `toolCall` followed by `replyToolCalls` for tool calls without text. Calling `replyToolCalls` with no configured calls throws `IllegalStateException`. Ollama chat accepts native tool calls as a JSON array of `{name, arguments?}` objects, where `arguments` is an object and `id` is optional.
- **CLIENT-67** MUST — Match tool results in the request history with `toolResultContains(text)` (Python `tool_result_contains`) on the `openai().chat`, `openai().responses`, `anthropic().messages`, `ollama().chat` and Gemini model builders; any string inside a result counts. Ollama and Gemini also offer `toolResult(name)`, matching the tool name; the other APIs do not send it, so their builders do not offer it. A result matches on every later turn that repeats it, and `toolResult` and `toolResultContains` may match different results.
- **CLIENT-25** MUST — `agentCard` serves the card on `GET <prefix>/.well-known/agent-card.json`.

Both clients take JSON for low-level MCP and A2A results. Kotlin also exposes the typed A2A builders in [the Kotlin specification](kotlin-client.md).

## Wire formats

- **SRV-80** MUST — Encode `openai.chat` and `openai.chat.stream` in the OpenAI Chat Completions format; a stream ends with `[DONE]`.
- **SRV-81** MUST — Include a usage chunk in an OpenAI stream when the request sets `stream_options.include_usage`.
- **SRV-130** MUST — Report token usage as the whitespace-separated words of the reply text, the same for a buffered and a streamed reply (a stream counts its joined chunks; Anthropic's final `message_delta` carries the count). Gemini `promptTokenCount` is the words of the request `contents` text parts and `totalTokenCount` the sum; a Gemini stream puts cumulative `usageMetadata` on every frame (GEMINI-6 to GEMINI-8 adjust these counts). OpenAI Responses `input_tokens` is the words of the request input; OpenAI Chat `prompt_tokens` and Anthropic `input_tokens` are fixed at 1.
- **SRV-82** MUST — Encode `openai.responses`, `openai.embeddings` and `openai.moderation` in the matching OpenAI formats.
- **SRV-83** MUST — Reject an unknown moderation category.
- **SRV-84** MUST — Encode `anthropic.messages` and `anthropic.messages.stream` in the Anthropic Messages format.
- **SRV-85** MUST — Accept `toolCalls` (`name`, optional `arguments` object and `id`) on OpenAI chat, Anthropic, Gemini and Ollama chat kinds, and default the finish reason to `tool_calls` or `tool_use` (OpenAI, Anthropic; Gemini `STOP`, Ollama `stop`). Gemini and Ollama send a call `id` only when set. Every LLM kind that supports a reply field uses the same name: `text`, `chunks`, `toolCalls`, `finishReason`, `messageId`, `model`. Gemini `messageId` becomes `responseId`; Ollama `finishReason` becomes `done_reason` (default `stop`).
- **SRV-86** MUST — Encode Ollama chat, generate and embed replies as JSON. Chat and generate also support NDJSON streaming. Ollama chat needs `text` or `toolCalls`, renders `toolCalls` `[{name, arguments?, id?}]` as `tool_calls` `[{id?, function: {name, arguments}}]`.
- ~~**SRV-87** MUST — Encode `gemini.generate` as JSON and `gemini.generate.stream` as SSE that ends with an empty-text chunk, or with the function-call chunk (SRV-78).~~ Retired: moved to GEMINI-3 in [the Gemini contract](gemini.md).
- ~~**SRV-78** MUST — Send `toolCalls` (`name`, optional `arguments` object) of `gemini.generate` and `gemini.generate.stream` as `functionCall` parts of the candidate's content, after the text; a stream sends them in its final frame instead of the empty-text part.~~ Retired: moved to GEMINI-4 in [the Gemini contract](gemini.md).
- **SRV-88** MUST — Echo the request `id` in `mcp.*` and `a2a.*` JSON-RPC replies; `a2a.*` may pin another `id`.
- **SRV-89** MUST — Send `a2a.stream` events without the JSON-RPC envelope when `bare` is true.
- **SRV-77** MUST — End an `a2a.stream` with a JSON-RPC error response carrying the request `id` (or the pinned one, SRV-88) when `error` (`code`, `message`, optional `data`) is set, after the `events`; reject `error` together with `bare` at registration.
- **SRV-79** MUST — Send `openai.responses.stream` `chunks` as Responses SSE events named by their `type`, in order: `response.created`, `response.in_progress`, `response.output_item.added`, `response.content_part.added`, one `response.output_text.delta` per chunk, `response.output_text.done`, `response.content_part.done`, `response.output_item.done`, then `response.completed` with the joined text. Every event carries a `sequence_number` counting from 0.
