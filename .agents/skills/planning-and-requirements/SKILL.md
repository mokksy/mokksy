---
name: planning-and-requirements
description: Use when planning a Mokksy or AI-Mocks feature, or when adding, changing, moving, splitting or retiring a requirement in specs/*.md, including extracting a provider's requirements into their own spec.
---

# Planning and requirements

Read [AGENTS.md](../../../AGENTS.md) first. Write the requirement before the test, and the test before the code.

**REQUIRED SUB-SKILL:** `spec17:spec17-requirements` for wording, stable IDs, approval and review records. This skill adds
only what is specific to this repository. Without the spec17 plugin, use `rg` over `specs/` for the lookups below.

## Shared or specific: decide before writing or moving

A rule belongs to the widest scope that follows it, even when today's task concerns one provider.

| The rule holds for | Spec |
|---|---|
| Any stub or request, no provider knowledge (matching, registration, streaming) | `specs/mokksy.md` |
| Every client's generic HTTP API | `specs/clients.md` |
| Two or more providers, or their builders | `specs/ai-mocks.md` |
| One language's client | `specs/{java,kotlin,python}-client.md`; TypeScript: `specs/clients.md` |
| Exactly one provider | `specs/<provider>.md`, ID prefix = provider name |

For each requirement, look for the same behaviour, field name or method name in:

- every spec, by text (`rg`), then spec17 `trace` for each neighbour
- the sibling providers' test files: spec17 `search_requirements` lists the IDs their tests carry
- spec17 `overlap`, for code that two specs cover
- the other providers' encoders (`rust/crates/mokksy-*/src`), `mokksy-core` and the client builders, which spec17 does not show when no requirement covers them

If a spec17 tool fails, say which one and search the `// [ID]` and `# [ID]` (Python) tags with `rg` instead.

Then report one line per requirement:

```text
ID | also followed by (or "none found: <what you searched>") | target spec
```

- A sentence that names one provider inside a list of providers (`Gemini STOP, Ollama stop`) is part of a shared rule. It stays; the provider spec does not repeat it.
- A shared rule with a per-provider exception stays shared and cites the exception's ID.
- Cite a shared rule by ID (`SRV-85`) instead of restating it.
- Behaviour that several providers share but no spec states: tell the user. Adding that contract is their decision.

## Writing

- One line: `- **ID** MUST|SHOULD|MAY — observable behaviour, with its conditions and errors.`
- Check the new ID is unused in every `specs/*.md`, including struck lines.
- Prefer extending an existing requirement over adding a near-duplicate.
- Never renumber or reuse. Retire or move a committed ID by striking it out with a pointer to its successor. An ID that was never committed is simply deleted.
- Approval is the user's: record `approve` only for IDs they name. `trace` shows approved text; check it before editing.
- Retag tests (`// [ID]`, Python `# [ID]`) in the same change. A test that exercises a shared rule keeps the shared ID.

## Planning

1. Read the current encoders, builders and specs. Report which requested items already work.
2. Verify wire formats in the installed official SDK sources, for every API variant (for example Developer API and Vertex AI), not from memory.
3. Design the client API across providers: same method names as the sibling builders, and signatures that make invalid states unrepresentable. A route or shape the server can tell from the request is not a client choice.
4. List the four clients (Java, Kotlin, TypeScript, Python), server, specs, official-SDK tests, `examples/` and docs. State what is left out and why.
5. Before finishing, `spec17` status shows no issues or dangling tags; without spec17, `rg` finds every ID you touched in its spec, every active one (including a successor) in a test tag where a test applies, and no retired one in a test tag. Commit only when the user asks.
