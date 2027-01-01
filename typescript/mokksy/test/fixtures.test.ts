import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync, readdirSync } from "node:fs";
import { Match, Mokksy, RegisteredStub, SseScript, StreamScript, type ChatApi, type StubAdmin, HttpStub } from "../src/index.ts";

const fixtures = new URL("../../../rust/crates/mokksy-client/fixtures/", import.meta.url);
const fixture = (name: string) => JSON.parse(readFileSync(new URL(`${name}.json`, fixtures), "utf8"));

/** A client that captures what its stubs register instead of sending it. */
function fakeClient() {
  const registered: any[] = [];
  const client = new Mokksy("http://mokksy.invalid");
  client.register = async (stub) => {
    registered.push(structuredClone(stub));
    return new RegisteredStub({} as StubAdmin, "fake");
  };
  return { registered, client };
}

const tallinn = (m: Mokksy) => m.openai.chat().model("gpt-4o").userMessageContains("Tallinn");

const builders: Record<string, (m: Mokksy) => Promise<unknown>> = {
  "openai-chat-text": (m) => m.openai.chat().model("gpt-6-luna").replyText("Hello"),
  "openai-chat-stream": (m) => m.openai.chat().model("gpt-6-luna").replyStream(["Hel", "lo"]),
  "anthropic-text": (m) => m.anthropic.messages().model("claude-sonnet-4-5").replyText("Hello"),
  "mcp-tool-text": (m) => m.mcp().method("tools/call").toolName("echo").replyToolText("pong"),
  "ollama-chat-stream": (m) => m.ollama.chat().model("llama3.2").replyStream(["Hel", "lo"]),
  "gemini-generate-text": (m) => m.gemini.generateContent().model("gemini-2.0-flash").replyText("Hello"),
  "a2a-result": (m) =>
    m.a2a("/a2a").method("SendMessage").replyResult({ message: { role: "ROLE_AGENT", parts: [{ text: "hi" }] } }),
  "http-get-raw": (m) => m.get("/hello").replyText("hello"),
  "openai-chat-once-error": (m) => tallinn(m).once().replyError(429, { message: "Slow down", retryAfterMs: 1_000 }),
  "openai-chat-tool-call": (m) => m.openai.chat().model("gpt-4o").userMessageContains("weather")
    .reply({ toolCall: { name: "get_weather", arguments: { city: "Tallinn" } } }),
  "http-post-json": (m) => m.post("/payments").replyJson({ id: "pay_1", status: "pending" }, { status: 201 }),
  "http-body-matchers": (m) => m.post("/orders").named("urgent order").priority(2).header("x-tenant", "t-1")
    .query("dryRun", "true").bodyContains("urgent").body("/customerId", 123).body("/note", Match.contains("urgent"))
    .body("/reference", Match.matches("ord-[0-9]+")).body("/total", Match.near(9.99))
    .body("/rate", Match.near(0.5, 0.01)).replyStatus(204),
  "stream-script": (m) => m.stream("/events").replyScript(new StreamScript({ chunkDelayMs: 5 })
    .send("Hel").send({ delta: "lo" }, { delayMs: 10 }).error("upstream failed").abort()),
  "sse-script": (m) => m.sse("/events").replyScript(new SseScript({ chunkDelayMs: 5 })
    .comment("keep-alive").send("Hel").send({ delta: "lo" }, { delayMs: 10, event: "delta", id: "1", retryMs: 3_000 })
    .sendRaw("data: cut").error("upstream failed").abort()),
  "sse-live": (m) => m.sse("/live").replyLive(),
  "gemini-count-tokens": (m) => m.gemini.countTokens().model("gemini-2.0-flash").reply(42, 7),
  "websocket-message": (m) =>
    m.webSocket("/realtime").onMessage().body("/type", "ping").reply(new StreamScript().send({ type: "pong" })),
  "live-stream": (m) => m.stream("/live").framing("ndjson").replyLive(),
  "openai-embeddings": (m) => m.openai.embeddings().model("text-embedding-3-small").replyEmbeddings([0.5, 0.25]),
  "openai-moderation": (m) => m.openai.moderations().reply({ flagged: true, category: { name: "violence", score: 0.5 } }),
};

for (const [name, build] of Object.entries(builders)) {
  test(`stub payload is the golden fixture ${name}`, async () => {
    // [CLIENT-66, CLIENT-97, CLIENT-100, CLIENT-106]
    const { registered, client } = fakeClient();
    await build(client);
    assert.deepEqual(registered, [fixture(name)]);
  });
}

const chatBuilders: Record<string, (m: Mokksy) => ChatApi> = {
  "openai.chat": (m) => m.openai.chat().temperature(0.5).topP(0.9),
  "openai.responses": (m) => m.openai.responses().temperature(0.5).topP(0.9),
  "anthropic.messages": (m) => m.anthropic.messages().temperature(0.5).topP(0.9),
  "gemini.generate": (m) => m.gemini.generateContent().temperature(0.5).topP(0.9),
  "ollama.chat": (m) => m.ollama.chat().temperature(0.5).topP(0.9),
};

/** The request fields of the matchers: temperature, topP, maxOutputTokens, user message, system message, tool result. */
const matchPaths: Record<string, string[]> = {
  "openai.chat": [
    "/temperature", "/top_p", "/max_completion_tokens", "/messages/[role=user]/content",
    "/messages/[role=system]/content", "/messages/[role=tool]/content",
  ],
  "openai.responses": [
    "/temperature", "/top_p", "/max_output_tokens", "/input",
    "/instructions", "/input/[type=function_call_output]/output",
  ],
  "anthropic.messages": [
    "/temperature", "/top_p", "/max_tokens", "/messages/[role=user]/content",
    "/system", "/messages/*/content/[type=tool_result]/content",
  ],
  "gemini.generate": [
    "/generationConfig/temperature", "/generationConfig/topP", "/generationConfig/maxOutputTokens", "/contents/[role=user]/parts",
    "/systemInstruction", "/contents/*/parts/*/functionResponse/response",
  ],
  "ollama.chat": [
    "/options/temperature", "/options/top_p", "/options/num_predict", "/messages/[role=user]/content",
    "/messages/[role=system]/content", "/messages/[role=tool]/content",
  ],
};

for (const [kind, build] of Object.entries(chatBuilders)) {
  test(`${kind} offers the common chat API`, async () => {
    // [CLIENT-68, CLIENT-24, CLIENT-101, CLIENT-102, SRV-85]
    const { registered, client } = fakeClient();
    const chat = build(client).maxOutputTokens(7)
      .userMessageContains("weather").systemMessageContains("brief").toolResultContains("sunny");
    const toolCall = [{ name: "weather", arguments: { city: "Tallinn" }, id: "call-1" }, { name: "time" }] as const;

    await chat.reply({ toolCall });
    await chat.replyText("Checking", { toolCall, delayMs: 3 });
    await chat.replyStream(["Checking"], { toolCall, chunkDelayMs: 5 });
    await chat.replyError(429, { message: "Slow down", retryAfterMs: 1_001 });

    const toolCalls = [{ name: "weather", arguments: { city: "Tallinn" }, id: "call-1" }, { name: "time", arguments: {} }];
    const replies = registered.map((s) => s.reply);
    assert.deepEqual(replies.slice(0, 3).map(({ kind, text, chunks }) => ({ kind, text, chunks })), [
      { kind, text: undefined, chunks: undefined },
      { kind, text: "Checking", chunks: undefined },
      { kind: `${kind}.stream`, text: undefined, chunks: ["Checking"] },
    ]);
    for (const reply of replies.slice(0, 3)) assert.deepEqual(reply.toolCalls, toolCalls);
    assert.equal(replies[1].delayMs, 3);
    assert.equal(replies[2].chunkDelayMs, 5);
    const error = `${kind.split(".")[0]}.error`;
    assert.deepEqual(replies[3], { kind: error, status: 429, message: "Slow down", headers: { "retry-after": "2" } });
    assert.equal(registered[3].priority, 1);
    const conditions = [{ near: 0.5 }, { near: 0.9 }, { equals: 7 }, { contains: "weather" }, { contains: "brief" }, { contains: "sunny" }];
    for (const { match } of registered) {
      assert.deepEqual(match.slice(0, 6), conditions.map((c, i) => ({ path: matchPaths[kind][i], ...c })));
    }
  });
}

test("Gemini routes follow the model, the API version and Vertex AI", async () => {
  // [GEMINI-1, GEMINI-2, GEMINI-10, GEMINI-11, CLIENT-117]
  const { registered, client } = fakeClient();
  await client.gemini.generateContent().replyText("any");
  await client.gemini.generateContent("v1beta").model("gemini-2.0-flash").replyStream(["a"]);
  await client.gemini.vertex("p", "l").generateContent().model("m").reply({ blockReason: "SAFETY" });
  await client.gemini.embedContent().model("e").replyEmbeddings([1], [2], { delayMs: 4 });
  await client.gemini.countTokens().model("m").reply(10, 3);
  await client.gemini.countTokens().replyError(403, { message: "no", type: "PERMISSION_DENIED" });

  assert.deepEqual(registered.map(({ path, pathIsRegex, reply }) => ({ path, pathIsRegex, reply })), [
    { path: "/v1/models/[^/:]+:generateContent", pathIsRegex: true, reply: { kind: "gemini.generate", text: "any" } },
    { path: "/v1beta/models/gemini-2.0-flash:streamGenerateContent", pathIsRegex: undefined,
      reply: { kind: "gemini.generate.stream", chunks: ["a"], model: "gemini-2.0-flash" } },
    { path: "/v1beta1/projects/p/locations/l/publishers/google/models/m:generateContent", pathIsRegex: undefined,
      reply: { kind: "gemini.generate", blockReason: "SAFETY", model: "m" } },
    { path: "/v1/models/e:(embedContent|batchEmbedContents|predict)", pathIsRegex: true,
      reply: { kind: "gemini.embed", delayMs: 4, embeddings: [[1], [2]] } },
    { path: "/v1/models/m:countTokens", pathIsRegex: undefined,
      reply: { kind: "raw", body: '{"totalTokens":10,"cachedContentTokenCount":3}' } },
    { path: "/v1/models/[^/:]+:countTokens", pathIsRegex: true,
      reply: { kind: "gemini.error", status: 403, message: "no", type: "PERMISSION_DENIED" } },
  ]);
});

test("every fixture has a builder", () => {
  // [CLIENT-66]
  const names = readdirSync(fixtures).filter((f) => f.endsWith(".json")).map((f) => f.replace(".json", ""));
  assert.deepEqual(names.sort(), Object.keys(builders).sort());
});

test("values that types cannot check fail before any request", async () => {
  // [CLIENT-109, CLIENT-98, CLIENT-104, CLIENT-66]
  const { registered, client } = fakeClient();
  const chat = client.openai.chat();
  await assert.rejects(chat.replyText("x", { delayMs: -1 }), RangeError);
  await assert.rejects(chat.replyStream(["x"], { chunkDelayMs: Infinity }), RangeError);
  await assert.rejects(chat.replyError(429, { message: "m", retryAfterMs: NaN }), RangeError);
  assert.throws(() => new StreamScript().send("x", { delayMs: -1 }), RangeError);
  assert.throws(() => new StreamScript({ chunkDelayMs: -1 }), RangeError);
  for (const status of [204, 205, 304]) {
    await assert.rejects(client.get("/x").replyText("body", { status }), /cannot have a body/);
    await assert.rejects(client.get("/x").reply({ status, body: "" }), /cannot have a body/);
  }
  for (const status of [200, 399, 600]) await assert.rejects(client.get("/x").replyError(status, { message: "m" }), RangeError);
  await assert.rejects(client.get("/x").replyError(400, {} as { message: string }), /one of message or json/);
  assert.throws(() => chat.body("/a", null), /null/);
  assert.throws(() => chat.body("/a", NaN), /JSON has no NaN/);
  assert.throws(() => chat.body("/a", { x: [Infinity] }), /JSON has no Infinity/);
  await assert.rejects(client.get("/x").replyJson({ a: NaN }), /JSON has no NaN/);
  await assert.rejects(client.get("/x").replyError(500, { json: [-Infinity] }), /JSON has no -Infinity/);
  assert.throws(() => Match.near(1, Infinity), RangeError);
  // durations are whole milliseconds
  await assert.rejects(chat.replyText("x", { delayMs: 1.5 }), RangeError);
  await assert.rejects(chat.replyStream(["x"], { chunkDelayMs: 0.5 }), RangeError);
  await assert.rejects(chat.replyError(429, { message: "m", retryAfterMs: 1.5 }), RangeError);
  assert.throws(() => new StreamScript().send("x", { delayMs: 1.5 }), RangeError);
  assert.throws(() => new StreamScript({ chunkDelayMs: 1.5 }), RangeError);
  for (const status of [200, 399, 600, 400.5]) await assert.rejects(chat.replyError(status, { message: "m" }), RangeError);
  for (const count of [-1, 1.5, NaN]) {
    await assert.rejects(client.gemini.countTokens().reply(count), RangeError);
    await assert.rejects(client.gemini.countTokens().reply(1, count), RangeError);
  }
  await assert.rejects(chat.priority(1.5).replyText("x"), RangeError);
  assert.throws(() => Match.near(NaN), RangeError);
  assert.equal(registered.length, 0);
  await chat.replyText("Hello", { delayMs: 0 });
  assert.deepEqual(registered[0].reply, { kind: "openai.chat", text: "Hello" });
});

test("reply data of the other endpoints", async () => {
  // [CLIENT-101, CLIENT-102, CLIENT-104, CLIENT-105, CLIENT-119, CLIENT-120]
  const { registered, client } = fakeClient();
  await client.openai.moderations().reply({ flagged: false });
  await client.openai.moderations().reply({ flagged: true, category: { name: "violence", score: 1 } });
  await client.gemini.generateContent().model("m").replyStream([], {
    part: { text: "p" }, safetyRating: { category: "c", probability: "LOW" }, usage: { totalTokenCount: 1 },
    finishReason: "MAX_TOKENS", messageId: "id",
  });
  await client.a2a().replyResult(1, { responseId: 7, delayMs: 2 });
  await client.post("/e").replyError(503, { json: { down: true } });
  await client.post("/e").priority(0).replyError(500, { message: "m" });
  await client.openai.chat().priority(0).replyError(500, { message: "m" });
  await client.openai.chat().priority(5).replyError(500, { message: "m" });

  assert.deepEqual(registered.slice(0, 5).map((s) => s.reply), [
    { kind: "openai.moderation", categories: [] },
    { kind: "openai.moderation", flagged: true, categories: [{ name: "violence", score: 1 }] },
    { kind: "gemini.generate.stream", chunks: [], finishReason: "MAX_TOKENS", messageId: "id", usage: { totalTokenCount: 1 },
      model: "m", parts: [{ text: "p" }], safetyRatings: [{ category: "c", probability: "LOW" }] },
    { kind: "a2a.result", delayMs: 2, id: 7, result: 1 },
    { kind: "raw", status: 503, body: { down: true } },
  ]);
  const offset = [{ path: "method", equals: "POST" }];
  assert.deepEqual(registered.slice(4).map(({ priority, match }) => ({ priority, match })), [
    { priority: 1, match: undefined }, { priority: undefined, match: undefined },
    { priority: undefined, match: offset }, { priority: 5, match: offset },
  ]);
});

test("builder methods return copies, so a prefix can be reused", async () => {
  // [CLIENT-93]
  const { registered, client } = fakeClient();
  const payloads = async <P>(prefix: P, derive: (p: P) => P, reply: (p: P) => Promise<unknown>) => {
    await reply(prefix);
    await reply(derive(prefix));
    await reply(prefix);
    const [before, derived, after] = registered.splice(0);
    assert.notDeepEqual(derived, before);
    assert.deepEqual(after, before);
  };
  await payloads(client.openai.chat().model("m"), (p) => p.once().header("h", "1").query("q", "1").bodyContains("b")
    .userMessageContains("u").priority(1).named("n").recordResponse(true), (p) => p.replyText("x"));
  await payloads(client.gemini.generateContent(), (p) => p.model("m").topK(1), (p) => p.replyText("x"));
  await payloads(client.webSocket("/ws").replyHeader("a", "1"), (p) => p.replyHeader("b", "2"),
    (p) => p.onOpen().reply(new StreamScript()));
  await payloads(client.stream("/s"), (p) => p.framing("ndjson"), (p) => p.replyLive());
});

test("WebSocket replies carry the script's chunk delay and keep the handshake matchers", async () => {
  // [CLIENT-114, CLIENT-84]
  const { registered, client } = fakeClient();
  const script = new StreamScript({ chunkDelayMs: 5 }).send("a");
  const socket = client.webSocket("/ws").header("h", "1");
  await socket.replyHeader("x", "y").onOpen().reply(script);
  await socket.onMessage().body("/type", "ping").once().reply(script);

  assert.deepEqual(registered, [
    { method: "GET", path: "/ws", headers: { h: "1" },
      reply: { kind: "websocket", chunkDelayMs: 5, open: [{ action: "send", data: "a" }], headers: { x: "y" } } },
    { method: "GET", path: "/ws", headers: { h: "1" }, once: true, match: [{ path: "/type", equals: "ping" }],
      reply: { kind: "websocketMessage", chunkDelayMs: 5, steps: [{ action: "send", data: "a" }] } },
  ]);
});

test("a script is immutable, so a prefix can be reused", () => {
  // [CLIENT-113, CLIENT-93]
  const prefix = new StreamScript({ chunkDelayMs: 2 }).send("a");
  const [b, c, closed] = [prefix.send("b"), prefix.error("c"), prefix.close()];
  const actions = (script: typeof closed) => script.steps().map((step) => (step as { action: string }).action);
  assert.deepEqual([actions(prefix), actions(b), actions(c), actions(closed)],
    [["send"], ["send", "send"], ["send", "error"], ["send", "close"]]);
  assert.deepEqual([b.chunkDelayMs, closed.chunkDelayMs], [2, 2]);
  assert.ok(b instanceof StreamScript);
});

test("what a subclass sets through copy stays with the copy", async () => {
  // [CLIENT-69, CLIENT-93]
  class Tagged extends HttpStub {
    private readonly tags: readonly string[] = [];
    tag(tag: string): this { return this.copy({ tags: [...this.tags, tag] }); }
    replyTags() { return this.replyJson([...this.tags]); }
  }
  const { registered, client } = fakeClient();
  const prefix = new Tagged(client, "/t").tag("a");
  await prefix.tag("b").header("h", "1").replyTags();
  await prefix.replyTags();
  assert.deepEqual(registered.map((stub) => stub.reply.body), [["a", "b"], ["a"]]);
});

test("single-valued shortcuts replace the earlier one; contains and body() add", async () => {
  // [CLIENT-68, CLIENT-93, CLIENT-123]
  const { registered, client } = fakeClient();
  await client.openai.chat().body("/model", "raw").model("a").temperature(0.1).topP(0.2).maxOutputTokens(1).seed(1)
    .userMessageContains("x").model("b").temperature(0.3).topP(0.4).maxOutputTokens(2).seed(2).userMessageContains("y")
    .replyText("ok");
  await client.anthropic.messages().topK(1).userId("u1").topK(2).userId("u2").replyText("ok");
  await client.ollama.generate().topK(1).seed(1).topK(2).seed(2).replyText("ok");
  await client.gemini.embedContent().taskType("A").outputDimensionality(1).taskType("B").outputDimensionality(2)
    .replyEmbeddings([1]);
  await client.mcp().method("a").toolName("t").resourceUri("r").method("b").promptName("p").resourceUri("s")
    .replyResult(1);
  await client.a2a().method("a").method("b").replyResult(1);
  await client.ollama.chat().body("/model", "raw").model("a").temperature(0.1).model("b").temperature(0.2)
    .topK(1).seed(1).topK(2).seed(2).replyText("ok");
  await client.openai.embeddings().model("a").inputContains("x").model("b").inputContains("y").replyEmbeddings([1]);

  const values = registered.map((s) => s.match.filter((m: any) => m.path !== "/stream")
    .map((m: any) => m.equals ?? m.near ?? m.contains));
  assert.deepEqual(values,
    [["raw", "b", 0.3, 0.4, 2, 2, "x", "y"], [2, "u2"], [2, 2], ["B", 2], ["b", "p", "s"], ["b"], ["raw", "b", 0.2, 2, 2], ["b", "x", "y"]]);
  assert.equal(registered[1].match[1].path, "/metadata/user_id");
});

test("reply data JSON cannot hold and out-of-range numbers fail before any request", async () => {
  // [CLIENT-109, CLIENT-26, GEMINI-10]
  const { registered, client } = fakeClient();
  const chat = client.openai.chat();
  const bad = [
    () => client.openai.embeddings().replyEmbeddings([NaN]),
    () => client.openai.moderations().reply({ category: { name: "violence", score: NaN } }),
    () => client.mcp().replyResult({ x: Infinity }),
    () => chat.reply({ toolCall: { name: "t", arguments: { n: NaN } } }),
    () => client.stream("/s").replyScript(new StreamScript().send({ x: NaN })),
    () => client.a2a().replyResult({ x: NaN }),
    () => client.a2a().replyEvents([NaN]),
    () => client.agentCard({ x: NaN }),
    () => client.get("/x").replyStatus(99),
    () => client.get("/x").replyStatus(600),
    () => client.get("/x").reply({ status: 150 }),
    () => client.get("/x").reply({ status: 200.5 }),
    async () => chat.seed(1.5),
    async () => chat.maxOutputTokens(1.5),
    async () => client.ollama.chat().topK(1.5),
    async () => client.ollama.generate().seed(1.5),
    async () => client.anthropic.messages().topK(1.5),
    async () => client.gemini.generateContent().seed(1.5),
    async () => client.gemini.embedContent().outputDimensionality(1.5),
    async () => new StreamScript().close({ code: 1.5 }),
    async () => client.mcp().replyRpcError(1.5, "m"),
    async () => client.a2a().replyRpcError(1.5, "m"),
    async () => client.a2a().replyEventsThenError([], 1.5, "m"),
  ];
  for (const [i, call] of bad.entries()) await assert.rejects(async () => call(), RangeError, `case ${i}`);
  // not wrapped: the call itself must reject rather than throw
  await assert.rejects(client.gemini.generateContent().replyText("x", { usage: { promptTokenCount: -1 } }), RangeError);
  await assert.rejects(client.gemini.generateContent().replyStream(["x"], { usage: { totalTokenCount: 1.5 } }), RangeError);
  assert.equal(registered.length, 0);
});

test("the agent card is a native object, with an optional delay", async () => {
  // [CLIENT-25, CLIENT-102, CLIENT-124]
  const { registered, client } = fakeClient();
  await client.agentCard({ name: "a" }, "/p", { delayMs: 5 });
  const notObjects: unknown[] = ['{"name":"a"}', [], 5, null, undefined, new Date(), new Map([["name", "a"]]),
    { toJSON: () => "a" }];
  for (const card of notObjects) await assert.rejects(client.agentCard(card as object), TypeError);
  for (const card of [{ x: NaN }, { x: [Infinity] }]) await assert.rejects(client.agentCard(card), RangeError);
  assert.deepEqual(registered, [{ method: "GET", path: "/p/.well-known/agent-card.json",
    reply: { kind: "raw", delayMs: 5, body: '{"name":"a"}' } }]);
});
