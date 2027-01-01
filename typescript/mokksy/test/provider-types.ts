import { Match, SseScript, StreamScript, type ChatApi, type LiveSse, type LiveStream, type LiveStub, type Mokksy, type MokksyScope, type RegisteredStub } from "../src/index.ts";

/** Compile-only: every `@ts-expect-error` line is a call that must not type-check. */
export async function invalidCalls(mokksy: Mokksy, scope: MokksyScope, stub: RegisteredStub) {
  // CLIENT-108 (manual)
  const openai = mokksy.openai.chat();
  const chats: ChatApi[] = [
    openai, mokksy.openai.responses(), mokksy.anthropic.messages(), mokksy.ollama.chat(), mokksy.gemini.generateContent(),
  ];
  for (const chat of chats) {
    chat.reply({ toolCall: [{ name: "get_weather", arguments: { cities: ["Tallinn"] } }, { name: "get_date" }] });
    // @ts-expect-error Arguments must be a JSON object at the top level.
    chat.reply({ toolCall: { name: "get_weather", arguments: ["Tallinn"] } });
    // @ts-expect-error Function values cannot be sent as JSON.
    chat.reply({ toolCall: { name: "get_weather", arguments: { city: () => "Tallinn" } } });
  }

  // an empty reply
  // @ts-expect-error
  openai.reply();
  // @ts-expect-error
  mokksy.openai.embeddings().replyEmbeddings();
  // @ts-expect-error
  openai.reply({});
  // @ts-expect-error
  openai.reply({ delayMs: 1 });
  // @ts-expect-error
  mokksy.gemini.generateContent().reply({ finishReason: "STOP" });
  // @ts-expect-error
  mokksy.ollama.generate().reply({});
  // @ts-expect-error
  mokksy.openai.moderations().reply({});
  // @ts-expect-error
  mokksy.get("/x").reply({});

  // chunk delay on a whole reply
  // @ts-expect-error
  openai.reply({ text: "x", chunkDelayMs: 1 });
  // @ts-expect-error
  openai.replyText("x", { chunkDelayMs: 1 });
  // @ts-expect-error
  mokksy.gemini.generateContent().replyText("x", { chunkDelayMs: 1 });
  // @ts-expect-error
  mokksy.get("/x").replyText("x", { chunkDelayMs: 1 });

  // an empty tool-call list
  // @ts-expect-error
  openai.reply({ toolCall: [] });
  // @ts-expect-error
  openai.replyStream([], { toolCall: [] });
  // @ts-expect-error
  mokksy.ollama.chat().reply({ toolCall: [] });

  // a blocked prompt has no content
  const gemini = mokksy.gemini.generateContent();
  await gemini.reply({ blockReason: "SAFETY", finishReason: "SAFETY" });
  await gemini.replyStream([], { blockReason: "SAFETY" });
  // @ts-expect-error
  gemini.reply({ text: "a", blockReason: "SAFETY" });
  // @ts-expect-error
  gemini.reply({ toolCall: { name: "f" }, blockReason: "SAFETY" });
  // @ts-expect-error
  gemini.reply({ part: { text: "p" }, blockReason: "SAFETY" });
  // @ts-expect-error
  gemini.replyText("a", { blockReason: "SAFETY" });
  // @ts-expect-error
  gemini.replyStream(["a"], { blockReason: "SAFETY" });
  // @ts-expect-error
  gemini.replyStream([], { blockReason: "SAFETY", toolCall: { name: "f" } });

  // the handshake header has no message to go with
  // @ts-expect-error
  mokksy.webSocket("/ws").replyHeader("a", "b").onMessage();
  // @ts-expect-error
  mokksy.webSocket("/ws").replyHeader("a", "b").header("c", "d").onMessage();
  await mokksy.webSocket("/ws").replyHeader("a", "b").header("c", "d").onOpen().reply(new StreamScript());

  // a live stream has no chunks to delay
  // @ts-expect-error
  mokksy.stream("/s").replyLive({ chunkDelayMs: 1 });

  // the reply decides the stub's type; an SSE connection is a live stream, not the other way round
  const sse: LiveStub<LiveStream> = await mokksy.sse("/e").replyLive();
  // @ts-expect-error
  const narrowed: LiveStub<LiveSse> = await mokksy.stream("/s").replyLive();
  // @ts-expect-error a scripted reply holds no connection
  (await mokksy.sse("/e").replyScript(new SseScript())).awaitConnection(1);
  // @ts-expect-error
  mokksy.sse("/e").replyScript(new StreamScript());
  // @ts-expect-error
  mokksy.stream("/s").replyScript(new SseScript());
  // @ts-expect-error
  mokksy.webSocket("/ws").onOpen().reply(new SseScript());
  // @ts-expect-error only server-sent events have event names
  new StreamScript().send("a", { event: "e" });
  const chained = await (await (await mokksy.sse("/e").replyLive()).awaitConnection(1)).send("a");
  await chained.comment("still an SSE connection");

  // any finish reason, the known ones suggested
  await openai.replyText("x", { finishReason: "something_new" });

  // text on a stream or error reply
  // @ts-expect-error
  openai.replyStream(["x"], { text: "x" });
  // @ts-expect-error
  openai.replyError(500, { message: "m", text: "x" });

  // errors
  mokksy.openai.chat().replyError(429, { message: "m", type: "rate_limit_error" });
  // @ts-expect-error A provider error needs a message.
  openai.replyError(500, {});
  // @ts-expect-error A provider builds its own body.
  openai.replyError(500, { message: "m", json: {} });
  // @ts-expect-error Ollama's error body has no type.
  mokksy.ollama.chat().replyError(500, { message: "m", type: "t" });
  // @ts-expect-error One of message or json.
  mokksy.get("/x").replyError(500, { message: "m", json: {} });
  // @ts-expect-error A plain HTTP error has no type.
  mokksy.get("/x").replyError(500, { message: "m", type: "t" });

  // matchers only where the provider's API has the field
  openai.seed(1);
  mokksy.anthropic.messages().topK(5);
  // @ts-expect-error OpenAI chat has no `top_k` field, so the stub could never match.
  openai.topK(5);
  // @ts-expect-error Anthropic messages have no `seed` field.
  mokksy.anthropic.messages().seed(1);
  // @ts-expect-error Ollama generate has no user messages.
  mokksy.ollama.generate().userMessageContains("x");
  // @ts-expect-error Responses has no finish reason.
  mokksy.openai.responses().reply({ text: "x", finishReason: "stop" });

  // endpoints without the verb
  // @ts-expect-error
  mokksy.ollama.embed().replyText("x");
  // @ts-expect-error A message has no HTTP response.
  mokksy.webSocket("/ws").onMessage().replyError(500, { message: "m" });
  // @ts-expect-error Only a reply follows onOpen().
  mokksy.webSocket("/ws").onOpen().once();

  // a scope inside a scope
  // @ts-expect-error
  scope.scope();
  // @ts-expect-error
  mokksy.scope().scope();
  const usable: MokksyScope = mokksy;

  // verify before a reply, and its argument
  // @ts-expect-error
  openai.verify(1);
  // @ts-expect-error
  stub.verify({ times: 1 });
  // @ts-expect-error A reply takes no destination.
  openai.replyText("x", { to: mokksy });

  // an ended script
  const ended = new StreamScript().send("a").close();
  // @ts-expect-error
  ended.send("b");
  // @ts-expect-error
  new StreamScript().abort().error("x");
  await mokksy.webSocket("/ws").onOpen().reply(ended);

  // @ts-expect-error Match has no public constructor.
  new Match({});
  await mokksy.a2a().replyBareEvents([]);
  // @ts-expect-error The HTTP+JSON binding has no JSON-RPC error frame or id.
  await mokksy.a2a().replyBareEvents([], { responseId: 1 });
  return usable;
}
