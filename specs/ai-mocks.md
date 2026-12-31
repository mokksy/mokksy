# AI-Mocks provider contracts

The Java, Kotlin, TypeScript and Python clients register provider stubs on the same Mokksy server. Generic HTTP behavior is defined in [the client contract](clients.md), and Gemini in [its own contract](gemini.md).

## Client API

- **CLIENT-20** MUST — Provide A2A (`a2a(path)`, `agentCard`) and MCP (`mcp(path)`) builders alongside the provider groups in CLIENT-27.
- **CLIENT-27** MUST — Group provider builders by provider: `openai` (`chat`, `responses`, `embeddings`, `moderations`; Kotlin still `moderation`), `anthropic` (`messages`), `gemini` (GEMINI-1, GEMINI-11) and `ollama` (`chat`, `generate`, `embed`). A group is a method in Java and a property elsewhere (CLIENT-117). Each provider's builders live in their own package (TypeScript: module).
- ~~**CLIENT-29** MUST — Every client stubs Gemini by model: `gemini(model, apiVersion = "v1")` in TypeScript, `gemini.generate(model, *, api_version="v1")` in Python and `gemini().model(model, apiVersion = "v1")` in Java and Kotlin. The stub serves the official routes `/{apiVersion}/models/{model}:generateContent` (`replyText`, function calls, `replyError`) and `/{apiVersion}/models/{model}:streamGenerateContent` (`replyStream`), and replies with `model` as the model version unless set. Java and Kotlin also keep `gemini().generate(path)` and `gemini().stream(path)` for a concrete route such as `GeminiStub.vertexPath(...)`.~~ Retired: moved to GEMINI-1 in [the Gemini contract](gemini.md).
- **CLIENT-28** MUST — Give each endpoint a builder type that offers only the matchers and replies that endpoint accepts. For example, `ollama().embed()` has `replyEmbeddings` but no `replyText`, and `ollama().generate()` has `promptContains` but no `userMessageContains`. (manual)
- **CLIENT-68** MUST — The `openai.chat`, `openai.responses`, `anthropic.messages`, `ollama.chat` and Gemini model builders implement the public `ChatApi` interface of their client: the matchers `maxOutputTokens`, `userMessageContains`, `systemMessageContains` and `toolResultContains`, and the replies. In TypeScript, Python and Java those are `reply`, `replyText`, `replyStream` and `replyError` (Python snake_case), with `toolCall` on the reply (CLIENT-101); Kotlin has the reply options `toolCall` and `delayBetweenChunks` and the replies `replyText`, `replyStream` and `replyToolCalls`. Names are the same for every provider, whatever its wire field is called, and the same in every client apart from casing (Python `max_output_tokens`). On Responses, `systemMessageContains` matches `instructions` and `userMessageContains` any string in `input`. In the Kotlin DSL, `responds` takes the reply text as `text` and `respondsStream` the stream as `chunks`. `temperature` and `topP` stay on the builders and outside `ChatApi`, because current Anthropic and OpenAI models reject them.
- **CLIENT-24** MUST — Every chat builder of CLIENT-68 adds tool calls (name, `arguments` and `id`) to the reply, with `{}` for missing `arguments` and SRV-85 deciding a missing `id`. The calls go with a text or a stream, or alone. TypeScript takes them as the reply field `toolCall`, one or a non-empty list, and Python as the keyword argument `tool_call`, a `ToolCall` or a non-empty tuple of them; in both an empty one does not type-check. Java takes them as `toolCall(name, arguments?, id?)` on the reply. Kotlin adds them with `toolCall(name, arguments?, id?)` and sends them alone with `replyToolCalls`, which without a configured call registers nothing and fails: `IllegalStateException`.
- **CLIENT-67** MUST — Match tool results in the request history with `toolResultContains(text)` (Python `tool_result_contains`) on the `openai().chat`, `openai().responses`, `anthropic().messages`, `ollama().chat` and Gemini model builders; any string inside a result counts. Ollama and Gemini also offer `toolResult(name)`, matching the tool name; the other APIs do not send it, so their builders do not offer it. A result matches on every later turn that repeats it, and `toolResult` and `toolResultContains` may match different results.
- **CLIENT-25** MUST — `agentCard` serves the card on `GET <prefix>/.well-known/agent-card.json`.

Both clients take JSON for low-level MCP and A2A results. Kotlin also exposes the typed A2A builders in [the Kotlin specification](kotlin-client.md).

## Client API

- **CLIENT-117** MUST — Name the endpoint builders `openai.moderations` and `gemini.generateContent`, `embedContent` and `countTokens`, the Gemini ones taking `model(..)`, with `countTokens().model(m).reply(total[, cached])`. Outside Java the provider groups of CLIENT-27 are properties and the endpoints stay methods, as in `openai.chat()`.
- **CLIENT-119** MUST — Make `replyError` on a provider stub register that provider's error kind (SRV-187) with its `status`, so the server builds the error body. A provider error reply has `message` (required), `type` and `retryAfter`, but no `json`; Ollama's has no `type`. A plain HTTP error reply has exactly one of `message` or `json`, and optionally `retryAfter`, but no `type`.
- **CLIENT-120** MUST — Remove the builder methods `toolCall`, `part`, `usage`, `safetyRating`, `category`, `finishReason`, `messageId`, `delay` and `delayBetweenChunks` and the replies `replyToolCalls`, `replyParts`, `replyBlocked`, `replyBlockedStream`, `replyFlagged` and `replyTokenCount`, whose data moves to the reply types: `replyBlocked` and `replyBlockedStream` become `reply` and `replyStream` with `blockReason`; `replyParts` becomes `reply` with `part`; `replyFlagged` becomes `reply` with `flagged` and `category`; `replyTokenCount` becomes `countTokens().model(m).reply(total[, cached])`; and `replyToolCalls` becomes `reply` with `toolCall` and no text, or `replyStream` with no chunks and `toolCall`. Stream and WebSocket scripts carry `chunkDelay`.

## Wire formats

- **SRV-80** MUST — Encode `openai.chat` and `openai.chat.stream` in the OpenAI Chat Completions format; a stream ends with `[DONE]`.
- **SRV-81** MUST — Include a usage chunk in an OpenAI stream when the request sets `stream_options.include_usage`.
- **SRV-130** MUST — Report token usage as the whitespace-separated words of the reply text, the same for a buffered and a streamed reply (a stream counts its joined chunks; Anthropic's final `message_delta` carries the count, Ollama chat and generate send it as `eval_count` on the last line). Gemini `promptTokenCount` is the words of the request `contents` text parts and `totalTokenCount` the sum; a Gemini stream puts cumulative `usageMetadata` on every frame (GEMINI-6 to GEMINI-8 adjust these counts). OpenAI Responses `input_tokens` is the words of the request input; OpenAI Chat `prompt_tokens`, Anthropic `input_tokens` and Ollama `prompt_eval_count` are fixed at 1.
- **SRV-82** MUST — Encode `openai.responses`, `openai.embeddings` and `openai.moderation` in the matching OpenAI formats. A Responses reply repeats the request's `tools`, `tool_choice`, `parallel_tool_calls`, `temperature` and `top_p`, defaulting to `[]`, `auto`, `true`, `1.0` and `1.0`.
- **SRV-83** MUST — Reject an unknown moderation category.
- **SRV-84** MUST — Encode `anthropic.messages` and `anthropic.messages.stream` in the Anthropic Messages format, with the nullable fields a mock has no value for sent as `null`. A streamed `tool_use` block sends an empty `input_json_delta`, then one with the whole arguments.
- **SRV-85** MUST — Accept `toolCalls` (`name`, optional `arguments` object and `id` string) on OpenAI chat, OpenAI Responses, Anthropic, Gemini and Ollama chat kinds, reject an `id` that is not a string, let a streaming kind with `toolCalls` leave out `chunks`, and default the finish reason to `tool_calls` or `tool_use` (OpenAI chat, Anthropic; Gemini `STOP`, Ollama `stop`; OpenAI Responses has none). OpenAI Responses sends each call as a `function_call` output item after the message, with the call `id` as `call_id`, and omits the message when there is no `text`, or `chunks` is absent or empty. Gemini and Ollama send a call `id` only when set. Every LLM kind that supports a reply field uses the same name: `text`, `chunks`, `toolCalls`, `finishReason`, `messageId`, `model`. Gemini `messageId` becomes `responseId`; Ollama `finishReason` becomes `done_reason` (default `stop`).
- **SRV-86** MUST — Encode Ollama chat, generate and embed replies as JSON. Chat and generate also support NDJSON streaming. Ollama chat needs `text` or `toolCalls`, renders `toolCalls` `[{name, arguments?, id?}]` as `tool_calls` `[{id?, function: {index, name, arguments}}]`. Reject `ollama.embed` `embeddings` that are not arrays of numbers.
- ~~**SRV-87** MUST — Encode `gemini.generate` as JSON and `gemini.generate.stream` as SSE that ends with an empty-text chunk, or with the function-call chunk (SRV-78).~~ Retired: moved to GEMINI-3 in [the Gemini contract](gemini.md).
- ~~**SRV-78** MUST — Send `toolCalls` (`name`, optional `arguments` object) of `gemini.generate` and `gemini.generate.stream` as `functionCall` parts of the candidate's content, after the text; a stream sends them in its final frame instead of the empty-text part.~~ Retired: moved to GEMINI-4 in [the Gemini contract](gemini.md).
- **SRV-88** MUST — Echo the request `id` in `mcp.*` and `a2a.*` JSON-RPC replies; `a2a.*` may pin another `id`.
- **SRV-89** MUST — Send `a2a.stream` events without the JSON-RPC envelope when `bare` is true.
- **SRV-77** MUST — End an `a2a.stream` with a JSON-RPC error response carrying the request `id` (or the pinned one, SRV-88) when `error` (`code`, `message`, optional `data`) is set, after the `events`; reject `error` together with `bare` at registration.
- **SRV-79** MUST — Send `openai.responses.stream` `chunks` as Responses SSE events named by their `type`, in order: `response.created`, `response.in_progress`, `response.output_item.added`, `response.content_part.added`, one `response.output_text.delta` per chunk, `response.output_text.done`, `response.content_part.done`, `response.output_item.done`, then `response.completed` with the joined text. Every event carries a `sequence_number` counting from 0. Each tool call (SRV-85) follows the message as `response.output_item.added`, one `response.function_call_arguments.delta`, `response.function_call_arguments.done` and `response.output_item.done`, before `response.completed`.

## Error replies

- **SRV-187** MUST — Accept the kinds `openai.error`, `anthropic.error`, `gemini.error` and `ollama.error` with a required `status` (400 to 599) and `message` and an optional string `type`, rejected for `ollama.error`, and reject a `status` outside that range at registration. Reply with that status, `content-type: application/json` and the body: OpenAI `{"error":{"message","type","param":null,"code":null}}`, Anthropic `{"type":"error","error":{"type","message"}}`, Gemini `{"error":{"code":status,"message","status":type}}`, Ollama `{"error":message}`. A missing `type` follows the table below.

| Status | `openai.error` | `anthropic.error` | `gemini.error` |
|---|---|---|---|
| 400 | `invalid_request_error` | `invalid_request_error` | `INVALID_ARGUMENT` |
| 401 | `invalid_request_error` | `authentication_error` | `UNAUTHENTICATED` |
| 402 | `invalid_request_error` | `billing_error` | `INVALID_ARGUMENT` |
| 403 | `invalid_request_error` | `permission_error` | `PERMISSION_DENIED` |
| 404 | `invalid_request_error` | `not_found_error` | `NOT_FOUND` |
| 409 | `invalid_request_error` | `conflict_error` | `ABORTED` |
| 413 | `invalid_request_error` | `request_too_large` | `INVALID_ARGUMENT` |
| 429 | `rate_limit_error` | `rate_limit_error` | `RESOURCE_EXHAUSTED` |
| 499 | `invalid_request_error` | `invalid_request_error` | `CANCELLED` |
| 500 | `server_error` | `api_error` | `INTERNAL` |
| 501 | `server_error` | `api_error` | `UNIMPLEMENTED` |
| 503 | `service_unavailable_error` | `api_error` | `UNAVAILABLE` |
| 504 | `server_error` | `timeout_error` | `DEADLINE_EXCEEDED` |
| 529 | `server_error` | `overloaded_error` | `INTERNAL` |
| other 4xx | `invalid_request_error` | `invalid_request_error` | `INVALID_ARGUMENT` |
| other 5xx | `server_error` | `api_error` | `INTERNAL` |

The `openai.error` defaults for [400](https://developers.openai.com/api/docs/guides/error-codes#fix-http-400-errors), [429](https://developers.openai.com/api/docs/guides/error-codes) and [503](https://developers.openai.com/api/docs/guides/error-codes#model-overload) come from OpenAI's documentation; every other cell of that column is our convention.
