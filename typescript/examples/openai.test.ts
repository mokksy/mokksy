import assert from "node:assert/strict";
import OpenAI from "openai";
import { server, test } from "./mokksy.ts";

const openaiAt = (baseUrl: string, timeout?: number) =>
  new OpenAI({ baseURL: `${baseUrl}/v1`, apiKey: "test-key", maxRetries: 0, timeout });
const newModel = () => `gpt-${crypto.randomUUID()}`;
const userHi = [{ role: "user" as const, content: "hi" }];
const weather = { city: "Tallinn" };

test("chat completion text and finish reason", async (mokksy) => {
  // [SRV-80]
  const openai = openaiAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.openai.chat().model(model).userMessageContains("say hello").replyText("Hello!");

  const completion = await openai.chat.completions.create({
    model, messages: [{ role: "user", content: "Please say hello" }],
  });

  assert.equal(completion.model, model);
  assert.equal(completion.choices[0].message.content, "Hello!");
  assert.equal(completion.choices[0].finish_reason, "stop");
});

test("chat completion tool call", async (mokksy) => {
  // [SRV-80, SRV-85, CLIENT-24]
  const openai = openaiAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.openai.chat().model(model).reply({ toolCall: { name: "get_weather", arguments: weather, id: "call-1" } });

  const { message, finish_reason } = (await openai.chat.completions.create({ model, messages: userHi })).choices[0];

  assert.ok(message.tool_calls);
  const call = message.tool_calls[0];
  assert.ok(call.type === "function");
  assert.equal(call.id, "call-1");
  assert.equal(call.function.name, "get_weather");
  assert.deepEqual(JSON.parse(call.function.arguments), weather);
  assert.equal(finish_reason, "tool_calls");
});

test("streams text and a usage chunk", async (mokksy) => {
  // [SRV-80, SRV-81, SRV-130]
  const openai = openaiAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.openai.chat().model(model).replyStream(["1", "2", "3"], { chunkDelayMs: 5 });

  const { data: stream, response } = await openai.chat.completions.create({
    model, messages: userHi, stream: true, stream_options: { include_usage: true },
  }).withResponse();
  assert.match(response.headers.get("content-type") ?? "", /^text\/event-stream/);
  let text = "";
  let usage: OpenAI.CompletionUsage | undefined;
  for await (const chunk of stream) {
    text += chunk.choices[0]?.delta?.content ?? "";
    usage = chunk.usage ?? usage;
  }

  assert.equal(text, "123");
  assert.equal(usage?.completion_tokens, 1);
});

test("streams two tool calls the SDK assembles from deltas", async (mokksy) => {
  // [SRV-80, SRV-85]
  const openai = openaiAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.openai.chat().model(model)
    .replyStream([], { toolCall: [{ name: "get_weather", arguments: weather }, { name: "get_time", arguments: { zone: "EET" } }] });

  const completion = await openai.chat.completions.stream({ model, messages: userHi }).finalChatCompletion();

  const calls = completion.choices[0].message.tool_calls?.map((c) => {
    assert.ok(c.type === "function");
    return [c.function.name, JSON.parse(c.function.arguments)];
  });
  assert.deepEqual(calls, [["get_weather", weather], ["get_time", { zone: "EET" }]]);
  assert.equal(completion.choices[0].finish_reason, "tool_calls");
});

for (const [status, type, error] of [
  [429, "rate_limit_error", OpenAI.RateLimitError],
  [400, "invalid_request_error", OpenAI.BadRequestError],
  [500, "server_error", OpenAI.InternalServerError],
] as const) {
  test(`HTTP ${status} becomes ${error.name}`, async (mokksy) => {
    // [SRV-73, CLIENT-23]
    const openai = openaiAt(mokksy.baseUrl);
    const model = newModel();
    await mokksy.openai.chat().model(model).replyError(status, { message: "nope", type });

    await assert.rejects(
      openai.chat.completions.create({ model, messages: userHi }),
      (e) => e instanceof error && e.status === status && e.type === type,
    );
  });
}

test("a 200 reply may carry wrong data, such as malformed tool call arguments", async (mokksy) => {
  // [SRV-145, SRV-73]
  const openai = openaiAt(mokksy.baseUrl);
  const model = newModel();
  const call = { id: "call-1", type: "function", function: { name: "get_weather", arguments: '{"city":' } };
  await mokksy.post("/v1/chat/completions").body("/model", model).replyJson({
    id: "c", object: "chat.completion", created: 0, model,
    choices: [{ index: 0, finish_reason: "tool_calls", message: { role: "assistant", content: null, tool_calls: [call] } }],
  });

  const completion = await openai.chat.completions.create({ model, messages: userHi });

  const [toolCall] = completion.choices[0].message.tool_calls ?? [];
  assert.ok(toolCall?.type === "function");
  assert.equal(toolCall.function.arguments, call.function.arguments);
  assert.throws(() => JSON.parse(toolCall.function.arguments), SyntaxError);
});

test("a reply slower than the SDK timeout raises APIConnectionTimeoutError", async (mokksy) => {
  // [SRV-70]
  const model = newModel();
  await mokksy.openai.chat().model(model).replyText("too late", { delayMs: 300 });

  await assert.rejects(
    openaiAt(mokksy.baseUrl, 50).chat.completions.create({ model, messages: userHi }),
    OpenAI.APIConnectionTimeoutError,
  );
});

test("embeddings (SDK default base64)", async (mokksy) => {
  // [SRV-82]
  const openai = openaiAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.openai.embeddings().model(model).inputContains("fox").replyEmbeddings([0.25, 0.5], [0.75, 1]);

  const result = await openai.embeddings.create({ model, input: ["quick fox", "lazy fox"] });

  assert.deepEqual(result.data.map((d) => d.embedding), [[0.25, 0.5], [0.75, 1]]);
});

test("embeddings as floats", async (mokksy) => {
  // [SRV-82]
  const openai = openaiAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.openai.embeddings().model(model).replyEmbeddings([0.25, 0.5]);

  const result = await openai.embeddings.create({ model, input: "fox", encoding_format: "float" });

  assert.deepEqual(result.data[0].embedding, [0.25, 0.5]);
});

test("rejects invalid embedding vectors at registration", async (mokksy) => {
  // [SRV-82, CLIENT-109]
  const openai = openaiAt(mokksy.baseUrl);
  const model = newModel();
  const embeddings = mokksy.openai.embeddings().model(model);
  await assert.rejects(embeddings.replyEmbeddings([NaN]), /JSON has no NaN/);
  // the server's rejection finishes the builder; the client's alone leaves it unfinished
  await assert.rejects(embeddings.replyEmbeddings([1e100]), /finite f32/);
  await assert.rejects(mokksy.register({
    method: "POST", path: "/v1/embeddings",
    reply: { kind: "openai.embeddings", embeddings: [1] },
  }), /finite f32/);
});

test("moderation", async (mokksy) => {
  // [SRV-82]
  const openai = openaiAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.openai.moderations().model(model)
    .reply({ flagged: true, category: { name: "violence", score: 0.9, inputTypes: ["text", "image"] } });

  const [result] = (await openai.moderations.create({ model, input: "some text" })).results;

  assert.equal(result.flagged, true);
  assert.equal(result.categories.violence, true);
  assert.equal(result.category_scores.violence, 0.9);
  assert.deepEqual(result.category_applied_input_types.violence, ["text", "image"]);
});

test("responses", async (mokksy) => {
  // [SRV-82, SRV-130]
  const openai = openaiAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.openai.responses().model(model).instructionsContains("pirate").inputContains("hello").replyText("Arr!");

  const response = await openai.responses.create({ model, instructions: "Talk like a pirate", input: "hello" });

  assert.equal(response.output_text, "Arr!");
  assert.equal(response.status, "completed");
  assert.deepEqual([response.usage?.input_tokens, response.usage?.output_tokens], [5, 1]);
});

test("responses stream and buffered stubs coexist for the same model", async (mokksy) => {
  // [SRV-79]
  const openai = openaiAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.openai.responses().model(model).inputContains("hello").replyText("Hello!");
  await mokksy.openai.responses().model(model).replyStream(["Ar", "r!"]);

  for (const stream of [undefined, false] as const) {
    const response = await openai.responses.create({ model, input: "hello", stream });
    assert.equal(response.output_text, "Hello!");
  }

  const stream = openai.responses.stream({ model, input: "hello" });
  const deltas: string[] = [];
  stream.on("response.output_text.delta", (e) => deltas.push(e.delta));
  const response = await stream.finalResponse();

  assert.deepEqual(deltas, ["Ar", "r!"]);
  assert.equal(response.output_text, "Arr!");
});

test("responses tool calls, buffered and streamed", async (mokksy) => {
  // [SRV-79, SRV-85, CLIENT-24]
  const openai = openaiAt(mokksy.baseUrl);
  const model = newModel();
  const toolCall = { name: "get_weather", arguments: weather, id: "call-1" };
  await mokksy.openai.responses().model(model).reply({ toolCall });
  await mokksy.openai.responses().model(model).replyStream(["Checking"], { toolCall });

  const buffered = await openai.responses.create({ model, input: "weather?" });
  const streamed = await openai.responses.stream({ model, input: "weather?" }).finalResponse();

  assert.deepEqual(buffered.output.map((o) => o.type), ["function_call"]);
  assert.equal(streamed.output_text, "Checking");
  for (const response of [buffered, streamed]) {
    const call = response.output.at(-1);
    assert.ok(call?.type === "function_call");
    assert.equal(call.name, "get_weather");
    assert.deepEqual(JSON.parse(call.arguments), weather);
    assert.equal(call.call_id, "call-1");
  }
});

test("scopes keep identical stubs apart", async () => {
  // [CLIENT-50, SRV-101, CLIENT-31]
  const model = newModel();
  const [a, b] = [server.scope(), server.scope()];
  const stubA = await a.openai.chat().model(model).header("authorization", "Bearer test-key").replyText("A");
  await b.openai.chat().model(model).replyText("B");
  const ask = async (scope: typeof a) =>
    (await openaiAt(scope.baseUrl).chat.completions.create({ model, messages: userHi })).choices[0].message.content;

  try {
    assert.deepEqual(await Promise.all([ask(a), ask(b)]), ["A", "B"]);
    assert.equal((await stubA.requests()).length, 1);
    await a.verifyNoUnexpectedRequests();
  } finally {
    await Promise.all([a.reset(), b.reset()]);
  }
});

test("matches a tool result in chat and responses history", async (mokksy) => {
  // [CLIENT-67]
  const openai = openaiAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.openai.chat().model(model).replyText("no result");
  await mokksy.openai.chat().model(model).toolResultContains("sunny").replyText("It is sunny.");
  await mokksy.openai.responses().model(model).replyText("no result");
  await mokksy.openai.responses().model(model).toolResultContains("sunny").replyText("It is sunny.");

  const plain = await openai.chat.completions.create({ model, messages: [{ role: "user", content: "sunny?" }] });
  const chat = await openai.chat.completions.create({
    model,
    messages: [
      { role: "user", content: "Weather?" },
      { role: "assistant", tool_calls: [{ id: "c1", type: "function", function: { name: "get_weather", arguments: "{}" } }] },
      { role: "tool", tool_call_id: "c1", content: [{ type: "text", text: "sunny" }] },
    ],
  });
  const response = await openai.responses.create({
    model,
    input: [
      { type: "function_call", call_id: "c1", name: "get_weather", arguments: "{}" },
      { type: "function_call_output", call_id: "c1", output: "sunny" },
    ],
  });

  assert.equal(plain.choices[0].message.content, "no result");
  assert.equal(chat.choices[0].message.content, "It is sunny.");
  assert.equal(response.output_text, "It is sunny.");
});

test("an openai.error reply raises the SDK's rate limit error", async (mokksy) => {
  // [SRV-187]
  const openai = openaiAt(mokksy.baseUrl);
  await mokksy.register({
    method: "POST", path: "/v1/chat/completions",
    reply: { kind: "openai.error", status: 429, message: "Slow down" },
  });

  await assert.rejects(openai.chat.completions.create({ model: newModel(), messages: userHi }), (error) => {
    assert.ok(error instanceof OpenAI.RateLimitError);
    assert.equal(error.message, "429 Slow down");
    assert.equal(error.type, "rate_limit_error");
    return true;
  });
});
