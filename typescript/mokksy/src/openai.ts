import { ChatStub, type ChatApi } from "./chat.ts";
import { Stub, streamIs, type Fields } from "./stub.ts";

/** OpenAI chat completions, served by {@link ChatStub}. */
export const openaiChatApi: ChatApi = {
  kind: "openai.chat", finishKey: "finishReason",
  systemPath: "/messages/[role=system]/content", maxTokensPath: "/max_completion_tokens",
};

/** OpenAI chat completions; unlike other {@link ChatStub}s it can match `seed`. */
export class OpenAIChatStub extends ChatStub {
  seed(v: number) { return this.matchEquals("/seed", v); }
  /** A tool result in the history contains `text`. */
  toolResultContains(text: string) { return this.matchContains("/messages/[role=tool]/content", text); }
}

/** OpenAI Responses API. */
export class ResponsesStub extends Stub {
  protected override errorPriority = 1;
  #toolCalls: object[] = [];
  model(v: string) { return this.matchEquals("/model", v); }
  temperature(v: number) { return this.matchNear("/temperature", v); }
  maxOutputTokens(v: number) { return this.matchEquals("/max_output_tokens", v); }
  instructionsContains(text: string) { return this.matchContains("/instructions", text); }
  /** Any string under `input` matches: text, image URL, file id or name. */
  inputContains(text: string) { return this.matchContains("/input", text); }
  userMessageContains(text: string) { return this.inputContains(text); }
  /** A tool result in the history contains `text`. */
  toolResultContains(text: string) { return this.matchContains("/input/[type=function_call_output]/output", text); }

  /** Adds a `function_call` output item to the reply. */
  toolCall(name: string, args: object) { this.#toolCalls.push({ name, arguments: args }); return this; }

  /** Buffered JSON; answers when `stream` is false or omitted. */
  replyText(text: string) { return this.#reply("openai.responses", { text }, false); }
  /** Replies with the tool calls and no text. For a stream, use `replyStream([])`. */
  replyToolCalls() { return this.#reply("openai.responses", {}, false); }
  /** SSE events (`response.output_text.delta` per chunk); answers only `stream: true`. */
  replyStream(chunks: string[]) { return this.#reply("openai.responses.stream", { chunks }, true); }

  #reply(kind: string, fields: Fields, stream: boolean) {
    const toolCalls = this.#toolCalls.length > 0 && { toolCalls: this.#toolCalls };
    return this.reply(kind, { ...fields, ...toolCalls }, "", [streamIs(stream, false)]);
  }
}

/** OpenAI embeddings. */
export class EmbeddingsStub extends Stub {
  model(v: string) { return this.matchEquals("/model", v); }
  inputContains(text: string) { return this.matchContains("/input", text); }

  /** Replies with these vectors in order as `data[i].embedding`; base64-encoded if the request asks for it, else floats. */
  replyEmbeddings(...vectors: number[][]) { return this.reply("openai.embeddings", { embeddings: vectors }); }
}

/** OpenAI moderation: the categories given are flagged; the rest are not. */
export class ModerationStub extends Stub {
  #categories: object[] = [];

  model(v: string) { return this.matchEquals("/model", v); }
  inputContains(text: string) { return this.matchContains("/input", text); }
  category(name: string, score: number, inputTypes?: string[]) {
    this.#categories.push({ name, score, ...(inputTypes && { inputTypes }) });
    return this;
  }

  replyFlagged(flagged: boolean) { return this.reply("openai.moderation", { ...(flagged ? { flagged } : {}), categories: this.#categories }); }
}
