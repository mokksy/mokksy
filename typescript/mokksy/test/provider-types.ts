import type { MokksyClient } from "../src/index.ts";

export function providerFixtures(mokksy: MokksyClient) {
  const gemini = mokksy.gemini("gemini-2.0-flash");
  const call = { name: "get_weather", args: { cities: ["Tallinn"] } };
  gemini.replyFunctionCalls(call, { name: "get_time" });
  gemini.replyStream(["Checking"], { functionCalls: [call] });

  // @ts-expect-error A function-only reply requires at least one call.
  gemini.replyFunctionCalls();
  // @ts-expect-error Arguments must be a JSON object at the top level.
  gemini.replyFunctionCalls({ name: "get_weather", args: ["Tallinn"] });
  // @ts-expect-error Function values cannot be sent as JSON.
  gemini.replyStream([], { functionCalls: [{ name: "get_weather", args: { city: () => "Tallinn" } }] });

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
