import { after, before, test } from "node:test";
import assert from "node:assert/strict";
import { AssertionError } from "node:assert";
import { EventQuery, Match, MessageEvent, Mokksy, StreamScript, WebSocketConnection, type MokksyScope } from "../src/index.ts";

// the server at MOKKSY_URL, or one started for this file
let server: Mokksy;

before(async () => { server = await Mokksy.open(); });
after(() => server.close());

const bytes = (text: string) => new TextEncoder().encode(text);

/** A client socket and what it saw: `text:…`, `binary:…`, `close:code reason`. */
function connect(mokksy: MokksyScope, path: string, protocols?: string[]) {
  const socket = new WebSocket(mokksy.baseUrl.replace(/^http/, "ws") + path, protocols);
  socket.binaryType = "arraybuffer";
  const seen: string[] = [];
  let wake = () => {};
  const push = (frame: string) => { seen.push(frame); wake(); };
  socket.onmessage = ({ data }) => push(typeof data === "string" ? `text:${data}` : `binary:${new TextDecoder().decode(data)}`);
  socket.onclose = ({ code, reason }) => push(`close:${code} ${reason}`);
  const opened = new Promise<void>((resolve, reject) => {
    socket.onopen = () => resolve();
    socket.onerror = () => reject(new Error(`Cannot connect to ${path}`));
  });
  // an abort also raises an error; the close that follows is what the tests look at
  opened.catch(() => {});
  const next = async () => {
    if (seen.length === 0) {
      await new Promise<void>((resolve, reject) => {
        const timer = setTimeout(() => reject(new Error("no frame within 5s")), 5_000);
        wake = () => { clearTimeout(timer); resolve(); };
      });
    }
    return seen.shift()!;
  };
  return { socket, opened, next };
}

async function scoped(block: (mokksy: MokksyScope, path: string) => Promise<void>) {
  const mokksy = new Mokksy(server.baseUrl).scope();
  try {
    await block(mokksy, `/ws-${crypto.randomUUID()}`);
  } finally {
    await mokksy.reset();
  }
}

test("open script plays text, binary and close", () => scoped(async (mokksy, path) => {
  // [CLIENT-84, CLIENT-114]
  const stub = await mokksy.webSocket(path)
    .onOpen().reply(new StreamScript().send("hello").sendBytes(bytes("raw")).close({ code: 4001, reason: "done" }));

  const client = connect(mokksy, path);

  assert.equal(await client.next(), "text:hello");
  assert.equal(await client.next(), "binary:raw");
  assert.equal(await client.next(), "close:4001 done");
  await stub.verify(1);
}));

test("replyHeader is sent with a refused handshake", () => scoped(async (mokksy, path) => {
  // [CLIENT-84]
  await mokksy.webSocket(path).replyHeader("WWW-Authenticate", "Bearer").replyError(401, { message: "no" });

  const response = await fetch(mokksy.baseUrl + path);

  assert.equal(response.status, 401);
  assert.equal(response.headers.get("www-authenticate"), "Bearer");
}));

test("replyHeader chooses the subprotocol", () => scoped(async (mokksy, path) => {
  // [CLIENT-84]
  await mokksy.webSocket(path).replyHeader("Sec-WebSocket-Protocol", "realtime").onOpen().reply(new StreamScript());

  const client = connect(mokksy, path, ["realtime"]);
  await client.opened;

  assert.equal(client.socket.protocol, "realtime");
}));

test("a message stub answers matching messages once and is verified", () => scoped(async (mokksy, path) => {
  // [CLIENT-84, SRV-171, SRV-176]
  await mokksy.webSocket(path).onOpen().reply(new StreamScript());
  const first = await mokksy.webSocket(path).onMessage().body("/type", "ping").once()
    .reply(new StreamScript().send("first"));
  const rest = await mokksy.webSocket(path).onMessage().body("/type", "ping")
    .reply(new StreamScript().send("again").close());
  const client = connect(mokksy, path);
  await client.opened;

  client.socket.send('{"type":"ping","n":1}');
  assert.equal(await client.next(), "text:first");
  client.socket.send('{"type":"ping","n":2}');
  assert.equal(await client.next(), "text:again");
  assert.equal(await client.next(), "close:1005 ");

  await first.verify(1);
  await rest.awaitRequests(1);
  assert.deepEqual((await rest.requests()).map((r) => r.body("/n")), [2]);
}));

test("a verification failure lists the messages that came close", () => scoped(async (mokksy, path) => {
  // [CLIENT-34, SRV-143]
  const realtime = await mokksy.webSocket(path).onOpen().reply(new StreamScript());
  const stub = await mokksy.webSocket(path).onMessage().body("", Match.contains("ping"))
    .reply(new StreamScript().send("pong"));
  const client = connect(mokksy, path);
  await client.opened;

  client.socket.send('"pang"');
  await (await realtime.awaitConnection(5_000)).awaitMessage();

  await assert.rejects(stub.verify(1),
    (e: Error) => e instanceof AssertionError && e.message.includes("Unmatched requests that came closest")
      && e.message.includes("ping"));
}));

test("unexpected messages fail verification", () => scoped(async (mokksy, path) => {
  // [CLIENT-87]
  const realtime = await mokksy.webSocket(path).onOpen().reply(new StreamScript());
  await mokksy.webSocket(path).onMessage().body("/type", "ping").reply(new StreamScript().send("pong"));
  const client = connect(mokksy, path);
  await client.opened;
  const connection = await realtime.awaitConnection(5_000);
  client.socket.send('{"type":"ping"}');
  await connection.awaitMessage();
  await mokksy.verifyNoUnexpectedMessages();

  client.socket.send("surprise");
  await connection.awaitMessage();

  await assert.rejects(mokksy.verifyNoUnexpectedMessages(), /Unexpected messages[\s\S]*surprise[\s\S]*type/);
}));

test("a connection sends and awaits messages in order", () => scoped(async (mokksy, path) => {
  // [CLIENT-80, CLIENT-85, CLIENT-86]
  const realtime = await mokksy.webSocket(path).onOpen().reply(new StreamScript());
  const client = connect(mokksy, path);
  await client.opened;
  client.socket.send('{"n":1}');
  client.socket.send(new Uint8Array([0, 255]));
  const connection = await realtime.awaitConnection(5_000);

  const text = await connection.awaitMessage(5_000);
  assert.equal(text.body("/n"), 1);
  assert.equal(text.binary, false);
  const binary = await connection.awaitMessageEvent();
  assert.deepEqual(binary.bodyBytes(), new Uint8Array([0, 255]));
  assert.equal(binary.binary, true);
  assert.equal(binary.handshake?.path, binary.path);
  // the handshake request and `open` have no frame
  assert.deepEqual((await mokksy.events(EventQuery.any())).map((e) => e.binary), [null, null, false, true]);
  await assert.rejects(connection.awaitMessage(100),
    (e: Error) => e instanceof AssertionError && e.message.includes(`received on ${connection.id}`)
      && e.message.includes(`exchange=#${binary.exchange} stream=${connection.id}`));

  await (await connection.send("hi")).sendBytes(bytes("raw"));
  await connection.close(4002, "bye");
  assert.equal(await client.next(), "text:hi");
  assert.equal(await client.next(), "binary:raw");
  assert.equal(await client.next(), "close:4002 bye");
  await assert.rejects(connection.send("late"), /Stream command rejected/);
}));

test("each open connection is handed out once, oldest first", () => scoped(async (mokksy, path) => {
  // [CLIENT-85]
  const realtime = await mokksy.webSocket(path).onOpen().reply(new StreamScript());
  const older = connect(mokksy, path);
  await older.opened;
  const newer = connect(mokksy, path);
  await newer.opened;
  older.socket.send('"older"');
  newer.socket.send('"newer"');

  const first = await realtime.awaitConnection(5_000);
  const second = await realtime.awaitConnection(5_000);

  assert.equal((await first.awaitMessage()).body(), "older");
  assert.equal((await second.awaitMessage()).body(), "newer");
  await assert.rejects(realtime.awaitConnection(100), /No connection of stub/);
}));

test("a connection closes without a code, or aborts without a close frame", () => scoped(async (mokksy, path) => {
  // [CLIENT-85]
  const realtime = await mokksy.webSocket(path).onOpen().reply(new StreamScript());

  const closed = connect(mokksy, path);
  await closed.opened;
  await (await realtime.awaitConnection(5_000)).close();
  assert.equal(await closed.next(), "close:1005 ");

  const aborted = connect(mokksy, path);
  await aborted.opened;
  await (await realtime.awaitConnection(5_000)).abort();
  // 1006: dropped without a close frame
  assert.equal(await aborted.next(), "close:1006 ");
}));

test("awaiting a connection ignores other stubs and times out", () => scoped(async (mokksy, path) => {
  // [CLIENT-85, CLIENT-62]
  const stream = await mokksy.stream(path).replyLive();
  const realtime = await mokksy.webSocket(path).onOpen().reply(new StreamScript());
  const response = fetch(mokksy.baseUrl + path, { method: "POST" }).then((r) => r.text());
  const live = await stream.awaitConnection(5_000);

  await assert.rejects(realtime.awaitConnection(200), new RegExp(`No connection of stub ${realtime.id}`));

  await live.close();
  await response;
}));


test("HTTP only features fail", () => scoped(async (mokksy, path) => {
  // [CLIENT-84]
  const error = new StreamScript().error("boom");

  await assert.rejects(mokksy.webSocket(path).onOpen().reply(error), /no WebSocket form/);
  await assert.rejects(mokksy.webSocket(path).onMessage().reply(error), /no WebSocket form/);
}));

test("awaitMessage rejects a stream chunk without a WebSocket handshake", async () => {
  // [CLIENT-85, CLIENT-89]
  const chunk = new MessageEvent({
    type: "chunk", seq: 2, exchange: 1, stream: "http-stream",
    method: "GET", path: "/events", headers: {}, body: "part", timestampMs: 1,
  });
  const connection = new WebSocketConnection({
    streamCommand: async () => {},
    awaitEvent: async (query) => query.filter([chunk])[0],
  }, "websocket");
  await assert.rejects(connection.awaitMessage(), {
    message: "The server returned a message without a WebSocket handshake for websocket",
  });
});
