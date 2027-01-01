// [SRV-80, SRV-145]
// snips-start: blog_stream
import assert from "node:assert/strict";
import { after, test } from "node:test";
import OpenAI from "openai";
import { Mokksy, SseScript } from "@mokksy/mokksy";

const mokksy = await Mokksy.start();
after(() => mokksy.close());
const openai = new OpenAI({
  baseURL: `${mokksy.baseUrl}/v1`, apiKey: "test-key", maxRetries: 0, timeout: 5_000,
});

async function renderReply(model: string, render: (text: string) => void) {
  const stream = await openai.chat.completions.create({
    model, messages: [{ role: "user", content: "When does the train leave?" }], stream: true,
  });
  let text = "";
  let finishReason: string | null = null;
  for await (const event of stream) {
    const choice = event.choices[0];
    const delta = choice?.delta?.content;
    if (delta) {
      text += delta;
      render(text);
    }
    finishReason = choice?.finish_reason ?? finishReason;
  }
  if (finishReason !== "stop") throw new Error("Reply did not finish normally");
  return text;
}
// snips-end: blog_stream

// snips-start: blog_stream_deltas
test("renders partial text before returning the completed reply", async () => {
  const model = "train-stream";
  await mokksy.openai.chat().model(model)
    .replyStream(["The train leaves", " at 18:10."]);

  const updates: string[] = [];
  const completed = await renderReply(model, (text) => updates.push(text));
  assert.deepEqual(updates, ["The train leaves", "The train leaves at 18:10."]);
  assert.equal(completed, "The train leaves at 18:10.");
});
// snips-end: blog_stream_deltas

// snips-start: blog_stream_rate_limit
test("renders nothing when the provider rejects the stream request", async () => {
  const model = "train-rate-limit";
  await mokksy.openai.chat().model(model).replyError(429, { message: "Too many requests", type: "rate_limit_error" });

  const updates: string[] = [];
  await assert.rejects(renderReply(model, (text) => updates.push(text)), OpenAI.RateLimitError);
  assert.deepEqual(updates, []);
});
// snips-end: blog_stream_rate_limit

// snips-start: blog_stream_dropped
test("keeps the partial text and fails when the connection drops", async () => {
  const model = "train-dropped";
  await mokksy.sse("/v1/chat/completions").body("/model", model).replyScript(
    new SseScript()
      .send({
        id: "chunk-1", object: "chat.completion.chunk", created: 0, model,
        choices: [{ index: 0, delta: { content: "The train leaves" }, finish_reason: null }],
      })
      .abort({ delayMs: 50 }),
  );

  const updates: string[] = [];
  await assert.rejects(renderReply(model, (text) => updates.push(text)));
  assert.deepEqual(updates, ["The train leaves"]);
});
// snips-end: blog_stream_dropped
