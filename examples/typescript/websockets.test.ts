import assert from "node:assert/strict";
import { afterEach, beforeEach, test } from "node:test";
import { Mokksy, MokksyServer, StreamScript, type MokksyScope } from "@mokksy/mokksy";

const server = await MokksyServer.start();
const root = new Mokksy(server.baseUrl);
let mokksy: MokksyScope;

beforeEach(() => {
  mokksy = root.scope();
});
afterEach(() => mokksy.reset());
test.after(() => server.close());

/** Stands in for the code under test: a WebSocket client that hands out what it receives, one by one. */
async function connect(path: string) {
  const socket = new WebSocket(`${mokksy.baseUrl.replace(/^http/, "ws")}${path}`);
  const frames: string[] = [];
  let wake = () => {};
  socket.onmessage = ({ data }) => (frames.push(data), wake());
  await new Promise((resolve, reject) => ((socket.onopen = resolve), (socket.onerror = reject)));
  return {
    send: (text: string) => socket.send(text),
    async next() {
      while (frames.length === 0) {
        await new Promise<void>((resolve, reject) => {
          const timer = setTimeout(() => reject(new Error("no frame within 5s")), 5_000);
          wake = () => (clearTimeout(timer), resolve());
        });
      }
      return frames.shift()!;
    },
  };
}

test("reply", async () => {
  // [CLIENT-84, CLIENT-87]
// snips-start: ts_websocket_reply
await mokksy.webSocket("/chat").onOpen().reply(new StreamScript().send({ type: "ready" }));
const pings = await mokksy.webSocket("/chat").onMessage()
  .body("/type", "ping")
  .reply(new StreamScript().send({ type: "pong" }));

const socket = await connect("/chat"); // your code
assert.equal(await socket.next(), '{"type":"ready"}');
socket.send('{"type":"ping"}');
assert.equal(await socket.next(), '{"type":"pong"}');

await pings.verify(1);
await mokksy.verifyNoUnexpectedMessages();
// snips-end: ts_websocket_reply
});

test("drive", async () => {
  // [CLIENT-85]
// snips-start: ts_websocket_drive
const feed = await mokksy.webSocket("/feed").onOpen().reply(new StreamScript());
const socket = await connect("/feed"); // your code
socket.send('{"type":"subscribe","topic":"prices"}');

const connection = await feed.awaitConnection(5_000);
const subscribe = await connection.awaitMessage();
assert.equal(subscribe.body("/topic"), "prices");

await connection.send({ price: 42 });
assert.equal(await socket.next(), '{"price":42}'); // your code received it

await connection.close(1001, "going away");
// snips-end: ts_websocket_drive
});
