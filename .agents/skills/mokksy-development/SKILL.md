---
name: mokksy-development
description: Use when adding, renaming, removing or reviewing a method of a Mokksy test client (Java, Kotlin, TypeScript, Python) or a provider stub builder, or when a feature exists for one provider or one client only.
metadata:
  author: Konstantin Pavlov
  version: "1.0"
---

# Test client API

Read [AGENTS.md](../../../AGENTS.md) first. Write the requirement with the
[planning-and-requirements](../planning-and-requirements/SKILL.md) skill, and tests with
[integration-testing](../integration-testing/SKILL.md).

**One concept has one name, for every provider and in all four clients.** A user who knows one builder knows the others.

A stub reads in one order: where (`openai.chat()`, `post(path)`), which requests (matchers, all optional), a `reply*`
call, which registers it, then `verify`. Builders are immutable. `reply` declares what answers a match; `send` transmits
one message. Reply data (`toolCall`, `delay`, `finishReason`) belongs to the reply, never to the builder. Write matcher
values qualified: `Match.contains`.

## Name

1. Search the sibling builders for the concept, not for the word: `rg -i 'token|limit' jvm/mokksy-client{,-kotlin}/src python/src typescript/mokksy/src`.
2. If a sibling has it, use its name, parameter order, defaults and errors.
3. If none has it, name the concept, not one provider's JSON field. Put the field in the matcher path and the doc comment.

| Concept | Name | Not |
|---|---|---|
| Output token limit | `maxOutputTokens` | `maxTokens`, `numPredict` |
| Tool or function call in the reply | `toolCall` on the reply | `functionCall`, `toolCalls(json)` |
| Reply text in the Kotlin DSL | `text` | `assistantContent`, `content` |

Only casing and idiom differ per language: Python `max_output_tokens`, keyword arguments and seconds; Java and Kotlin use
overloads.

## Place

| The feature works for | Put it in |
|---|---|
| Every chat provider, on its current models | `ChatApi` of each client first; the compiler or pyright then lists the builders that lack it |
| Some chat providers | Those builders only, under one name |
| One endpoint | That builder (CLIENT-28) |

Offer a matcher or reply only where the provider's API has the field. An API without it is the one reason for a gap
between providers; state it in the spec. A gap between clients also needs a reason in the spec.
Check the installed official SDK and the provider docs, not memory: providers drop fields (`temperature` on Anthropic).

## Wrong data

Mokksy is a simulator: a test must be able to send any data, wrong data included, to see how the system under test
handles it (SRV-145).

- Provider replies (`reply`, `replyText`, `replyStream`) keep the provider's wire format. Do not add an option
  whose only purpose is to break it. Wrong data goes through a plain HTTP stub, which takes any final status, and the `sendRaw` step of a `stream` or `sse` script, and `register(json)` with the `raw`,
  `stream` or `sse` kinds, which can also drop the connection.
- Values of the right type still reach the wire as given. Don't restrict them to the values the provider documents: any
  finish reason, model, tool name or argument object must be accepted by the client and the server.
- The server may reject only a stub it cannot encode or that is likely a mistake: an unknown field, a wrong JSON type,
  a missing required field (SRV-26).

## Finish in one change

- [ ] Requirement in `specs/`, with the error for each client
- [ ] Rust encoder, if the server needs a new field
- [ ] Java, Kotlin (builder and DSL), TypeScript, Python
- [ ] Every provider in the common tests: `ChatApiTest` (Java, Kotlin), `fixtures.test.ts`, `test_fixtures.py`
- [ ] A test with the provider's official SDK
- [ ] `make apidump`, and the exports in `index.ts` and `__init__.py`
- [ ] Removed or renamed methods under "Breaking changes" in `CHANGELOG.md`, with the replacement
- [ ] READMEs, `examples/` and the mokksy.dev repository; `rg` finds no use of an old name

Old and new names do not live side by side: before 1.0, rename and list the break.
