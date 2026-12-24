import type { MokksyClient } from "../src/index.ts";

export function providerFixtures(mokksy: MokksyClient) {
  const gemini = mokksy.gemini("gemini-2.0-flash");
  for (const chat of [gemini, mokksy.openaiChat(), mokksy.openaiResponses(), mokksy.anthropicMessages(), mokksy.ollamaChat()]) {
    chat.toolCall("get_weather", { cities: ["Tallinn"] }).toolCall("get_time", {}, "call-1").toolCall("get_date");
    // @ts-expect-error Arguments must be a JSON object at the top level.
    chat.toolCall("get_weather", ["Tallinn"]);
    // @ts-expect-error Function values cannot be sent as JSON.
    chat.toolCall("get_weather", { city: () => "Tallinn" });
  }

  mokksy.openaiChat().seed(1);
  mokksy.anthropicMessages().topK(5);
  // @ts-expect-error OpenAI chat has no `top_k` field, so the stub could never match.
  mokksy.openaiChat().topK(5);
  // @ts-expect-error Anthropic messages have no `seed` field, so the stub could never match.
  mokksy.anthropicMessages().seed(1);

  const a2a = mokksy.a2a();
  a2a.replyBareEvents([]);
  a2a.replyEventsThenError([], -32001, "Task vanished");

  // @ts-expect-error The HTTP+JSON binding has no JSON-RPC error frame.
  a2a.replyBareEvents([], { code: -32001, message: "Task vanished" });
}
