# Gemini provider contract

The `gemini.*` kinds and the Gemini builders of the Java, Kotlin, TypeScript and Python clients, for the Gemini Developer
API and Vertex AI. Behavior shared by all providers is defined in [the provider contracts](ai-mocks.md).

## Client API

- **GEMINI-1** MUST — Every client stubs Gemini by model: `gemini(model, apiVersion = "v1")` in TypeScript, `gemini.generate(model, *, api_version="v1")` in Python and `gemini().model(model, apiVersion = "v1")` in Java and Kotlin. The stub serves the official routes `/{apiVersion}/models/{model}:generateContent` (`replyText`, function calls, `replyError`) and `/{apiVersion}/models/{model}:streamGenerateContent` (`replyStream`), and replies with `model` as the model version unless set. Java and Kotlin also keep `gemini().generate(path)` and `gemini().stream(path)` for a concrete route such as `GeminiStub.vertexPath(...)`.
- **GEMINI-2** MUST — `gemini().vertex(project, location)` in Java and Kotlin, `gemini.vertex(project, location)` in Python and a third `{project, location}` argument in TypeScript serve the GEMINI-1 and GEMINI-11 routes under `/{apiVersion}/projects/{project}/locations/{location}/publishers/google/models/{model}`, where `apiVersion` defaults to `v1beta1`.
- **GEMINI-10** MUST — Gemini model stubs match function results (CLIENT-67) and reply with `usage`, raw parts, `safetyRating`, `replyBlocked`, `replyBlockedStream` and `replyTokenCount(total, cached?)`. The last answers `:countTokens` with `{totalTokens, cachedContentTokenCount?}`.
- **GEMINI-11** MUST — The Gemini embed stub (`gemini().embed(model)`, TypeScript `geminiEmbed`, Python `gemini.embed`) offers `taskType`, `outputDimensionality`, `inputContains` and `replyEmbeddings` with at least one vector. One stub answers `:embedContent`, `:batchEmbedContents` and `:predict`, on the Developer API and Vertex AI, with the same conditions on each. `replyError` (CLIENT-36) answers the same routes.

## Wire formats

- **GEMINI-3** MUST — Encode `gemini.generate` as JSON and `gemini.generate.stream` as SSE that ends with an empty-text chunk, or with the chunk carrying `parts` and function calls (GEMINI-4, GEMINI-8); a blocked prompt is the single frame of GEMINI-7.
- **GEMINI-4** MUST — Send `toolCalls` of `gemini.generate` and `gemini.generate.stream` (SRV-85) as `functionCall` parts of the candidate's content, after the text; a stream sends them in its final frame instead of the empty-text part.
- **GEMINI-6** MUST — Accept `usage` on `gemini.generate` and `gemini.generate.stream`: its `usageMetadata` fields replace the counts of SRV-130 on every frame, and unless it sets `totalTokenCount` the total is `promptTokenCount + candidatesTokenCount + thoughtsTokenCount + toolUsePromptTokenCount`.
- **GEMINI-7** MUST — When a stub sets `blockReason`, reply without `candidates`, with `promptFeedback` `{blockReason, safetyRatings?}` and prompt-only usage; a stream sends that single frame. Reject `blockReason` together with `text`, `toolCalls`, `parts` or non-empty `chunks`.
- **GEMINI-8** MUST — Send `parts` (Gemini `Part` objects) as given, before `text` and `toolCalls`, and in a stream's final frame together with the function calls. Send `safetyRatings` on the candidate, or on `promptFeedback` when blocked. `candidatesTokenCount` also counts the `text` parts that are not thoughts.
- **GEMINI-9** MUST — Encode `gemini.embed` `embeddings` as `{"embeddings":[{"values"}]}` when the request has `requests` (`batchEmbedContents`), as `{"predictions":[{"embeddings":{"values"}}]}` when it has `instances` (`predict`), otherwise as `{"embedding":{"values"}}` with the first vector (`embedContent`). Reject missing or empty `embeddings` and a vector that is not an array of numbers.
