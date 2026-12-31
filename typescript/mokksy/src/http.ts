import type { JsonValue } from "./journal.ts";
import {
  defined, finiteJson, retryAfterHeaders, type AtLeastOne, type HttpError, type ReplyOptions,
} from "./reply.ts";
import { Stub, type RegisteredStub } from "./stub.ts";

export type HttpOptions = ReplyOptions & { status?: number; headers?: Record<string, string> };
/** A reply as given: a `body` is sent as is, as `application/json` unless `headers` has a `content-type`. */
export type HttpReply = ReplyOptions & AtLeastOne<{ status: number; body: string; headers: Record<string, string> }>;

// the server sends a string as it is, and a missing or null body as nothing
const jsonBody = (value: JsonValue) => {
  const text = finiteJson(value);
  return value === null || typeof value !== "object" ? text : value;
};

/** A stub whose `replyError` is an ordinary HTTP response. */
export class PlainStub extends Stub {
  async replyError(status: number, error: HttpError): Promise<RegisteredStub> {
    const { message, json, retryAfterMs, delayMs } = error;
    if ((message === undefined) === (json === undefined)) throw new Error("replyError takes one of message or json");
    const body = message ?? jsonBody(json as JsonValue);
    return this.answerError("raw", {
      status, body, delayMs, headers: retryAfterHeaders(retryAfterMs),
      contentType: message === undefined ? undefined : "text/plain",
    });
  }
}

/** A stub of any HTTP endpoint, returned by `get`, `post` and the other verbs. */
export class HttpStub extends PlainStub {
  reply(reply: HttpReply): Promise<RegisteredStub> { return this.raw(reply); }
  /** `text/plain`, status 200 unless set. */
  replyText(text: string, options: HttpOptions = {}): Promise<RegisteredStub> {
    return this.raw({ ...options, body: text, contentType: "text/plain" });
  }
  /** `application/json`, status 200 unless set. */
  async replyJson(value: JsonValue, options: HttpOptions = {}): Promise<RegisteredStub> {
    return this.raw({ ...options, body: jsonBody(value) });
  }
  /** A status and no body. */
  replyStatus(status: number, options: Omit<HttpOptions, "status"> = {}): Promise<RegisteredStub> {
    return this.raw({ ...options, status });
  }

  private async raw({ status, ...fields }: { status?: number; [field: string]: unknown }): Promise<RegisteredStub> {
    if (status !== undefined && !(Number.isInteger(status) && status >= 200 && status <= 599)) {
      throw new RangeError(`a status is from 200 to 599, got ${status}`);
    }
    if (fields.body !== undefined && [204, 205, 304].includes(status!)) throw new Error(`Status ${status} cannot have a body`);
    return this.answer("raw", defined({ status: status === 200 ? undefined : status, ...fields }));
  }
}
