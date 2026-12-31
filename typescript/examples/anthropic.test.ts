import assert from "node:assert/strict";
import Anthropic from "@anthropic-ai/sdk";
import { test } from "./mokksy.ts";

const anthropicAt = (baseUrl: string, timeout?: number) =>
  new Anthropic({ baseURL: baseUrl, apiKey: "test-key", maxRetries: 0, timeout });
const newModel = () => `claude-${crypto.randomUUID()}`;
const userHi = [{ role: "user" as const, content: "hi" }];
const weather = { city: "Tallinn" };

test("message text, stop reason, output tokens and model echo", async (mokksy) => {
  // [SRV-84]
  const anthropic = anthropicAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.anthropic.messages().model(model).userMessageContains("say hello").replyText("Hello there world");

  const message = await anthropic.messages.create({
    model, max_tokens: 100, messages: [{ role: "user", content: "Please say hello" }],
  });

  const [block] = message.content;
  assert.ok(block.type === "text");
  assert.equal(block.text, "Hello there world");
  assert.equal(message.stop_reason, "end_turn");
  assert.equal(message.model, model);
  assert.equal(message.usage.output_tokens, 3);
  assert.equal(message.usage.cache_read_input_tokens, 0);
  assert.equal(message.stop_details, null);
  assert.equal(block.citations, null);
});

test("system prompt, temperature and max tokens matchers accept the SDK request", async (mokksy) => {
  // [SRV-84]
  const anthropic = anthropicAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.anthropic.messages().model(model).systemMessageContains("pirate").temperature(0.5).maxOutputTokens(77)
    .replyText("Arr!");

  const message = await anthropic.messages.create({
    model,
    system: [{ type: "text", text: "Talk like a pirate", cache_control: { type: "ephemeral" } }],
    // @ts-expect-error @anthropic-ai/sdk 1.x dropped the typed `temperature` parameter
    temperature: 0.5,
    max_tokens: 77,
    messages: userHi,
  });

  const [block] = message.content;
  assert.ok(block.type === "text");
  assert.equal(block.text, "Arr!");
});

test("custom finish reason becomes stop_reason", async (mokksy) => {
  // [SRV-84]
  const anthropic = anthropicAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.anthropic.messages().model(model).replyText("cut o", { finishReason: "max_tokens" });

  const message = await anthropic.messages.create({ model, max_tokens: 100, messages: userHi });

  assert.equal(message.stop_reason, "max_tokens");
});

test("tool call", async (mokksy) => {
  // [SRV-84, SRV-85, CLIENT-24]
  const anthropic = anthropicAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.anthropic.messages().model(model).reply({ toolCall: { name: "get_weather", arguments: weather, id: "call-1" } });

  const message = await anthropic.messages.create({ model, max_tokens: 100, messages: userHi });

  assert.equal(message.stop_reason, "tool_use");
  const [block] = message.content;
  assert.ok(block.type === "tool_use");
  assert.equal(block.id, "call-1");
  assert.equal(block.name, "get_weather");
  assert.deepEqual(block.input, weather);
  assert.deepEqual(block.caller, { type: "direct" });
});

test("streams text deltas and final usage", async (mokksy) => {
  // [SRV-84, SRV-130]
  const anthropic = anthropicAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.anthropic.messages().model(model).replyStream(["1", "2", "3"], { chunkDelayMs: 5 });

  const stream = anthropic.messages.stream({ model, max_tokens: 100, messages: userHi });
  const deltas: string[] = [];
  stream.on("text", (delta) => deltas.push(delta));
  const message = await stream.finalMessage();

  assert.deepEqual(deltas, ["1", "2", "3"]);
  assert.deepEqual(message.content.map((b) => b.type === "text" && b.text), ["123"]);
  assert.equal(message.stop_reason, "end_turn");
  assert.equal(message.usage.output_tokens, 1);
});

test("streams text then a tool call", async (mokksy) => {
  // [SRV-84, SRV-85]
  const anthropic = anthropicAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.anthropic.messages().model(model).replyStream(["Let me ", "check"], { toolCall: { name: "get_weather", arguments: weather } });

  const message = await anthropic.messages.stream({ model, max_tokens: 100, messages: userHi }).finalMessage();

  const [text, call] = message.content;
  assert.ok(text.type === "text" && call?.type === "tool_use");
  assert.equal(text.text, "Let me check");
  assert.deepEqual([call.name, call.input], ["get_weather", weather]);
  assert.equal(message.stop_reason, "tool_use");
});

test("streams two tool calls the SDK assembles from input_json_delta", async (mokksy) => {
  // [SRV-84, SRV-85]
  const anthropic = anthropicAt(mokksy.baseUrl);
  const model = newModel();
  await mokksy.anthropic.messages().model(model)
    .replyStream([], { toolCall: [{ name: "get_weather", arguments: weather }, { name: "get_time", arguments: { zone: "EET" } }] });

  const message = await anthropic.messages.stream({ model, max_tokens: 100, messages: userHi }).finalMessage();

  const calls = message.content.map((b) => {
    assert.ok(b.type === "tool_use");
    return [b.name, b.input];
  });
  assert.deepEqual(calls, [["get_weather", weather], ["get_time", { zone: "EET" }]]);
  assert.equal(message.stop_reason, "tool_use");
});

for (const [status, type, error] of [
  [429, "rate_limit_error", Anthropic.RateLimitError],
  [400, "invalid_request_error", Anthropic.BadRequestError],
  [529, "overloaded_error", Anthropic.InternalServerError],
] as const) {
  test(`HTTP ${status} becomes ${error.name}`, async (mokksy) => {
    // [SRV-73, CLIENT-23]
    const anthropic = anthropicAt(mokksy.baseUrl);
    const model = newModel();
    await mokksy.anthropic.messages().model(model)
      .replyError(status, { type, message: "nope" });

    await assert.rejects(
      anthropic.messages.create({ model, max_tokens: 100, messages: userHi }),
      (e: any) => e instanceof error && e.status === status && (e.error as any)?.error?.type === type,
    );
  });
}

test("a reply slower than the SDK timeout raises APIConnectionTimeoutError", async (mokksy) => {
  // [SRV-70]
  const model = newModel();
  await mokksy.anthropic.messages().model(model).replyText("too late", { delayMs: 300 });

  await assert.rejects(
    anthropicAt(mokksy.baseUrl, 50).messages.create({ model, max_tokens: 100, messages: userHi }),
    Anthropic.APIConnectionTimeoutError,
  );
});

test("matches a tool result in the history", async (mokksy) => {
  // [CLIENT-67]
  const anthropic = new Anthropic({ baseURL: mokksy.baseUrl, apiKey: "test-key", maxRetries: 0 });
  const model = `claude-${crypto.randomUUID()}`;
  await mokksy.anthropic.messages().model(model).replyText("no result");
  await mokksy.anthropic.messages().model(model).toolResultContains("sunny").replyText("It is sunny.");

  const ask = async (messages: Anthropic.MessageParam[]) => {
    const message = await anthropic.messages.create({ model, max_tokens: 64, messages });
    return message.content[0].type === "text" ? message.content[0].text : "";
  };

  assert.equal(await ask([{ role: "user", content: "sunny?" }]), "no result");
  assert.equal(await ask([
    { role: "user", content: "Weather?" },
    { role: "assistant", content: [{ type: "tool_use", id: "t1", name: "get_weather", input: {} }] },
    { role: "user", content: [{ type: "tool_result", tool_use_id: "t1", content: "sunny" }] },
  ]), "It is sunny.");
});

test("an anthropic.error reply raises the SDK's rate limit error", async (mokksy) => {
  // [SRV-187]
  const anthropic = anthropicAt(mokksy.baseUrl);
  await mokksy.register({
    method: "POST", path: "/v1/messages",
    reply: { kind: "anthropic.error", status: 429, message: "Slow down" },
  });

  const call = anthropic.messages.create({ model: newModel(), max_tokens: 100, messages: userHi });

  await assert.rejects(call, (error) => {
    assert.ok(error instanceof Anthropic.RateLimitError);
    const body = { type: "error", error: { type: "rate_limit_error", message: "Slow down" } };
    assert.deepEqual(error.error, body);
    assert.equal(error.type, "rate_limit_error");
    assert.match(error.message, /Slow down/);
    return true;
  });
});
