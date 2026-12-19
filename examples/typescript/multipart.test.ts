import assert from "node:assert/strict";
import { afterEach, beforeEach, test } from "node:test";
import { MokksyClient, MokksyServer } from "@mokksy/mokksy";

const server = await MokksyServer.start();
const root = new MokksyClient(server.baseUrl);
let mokksy: MokksyClient;

beforeEach(() => {
  mokksy = root.scope();
});
afterEach(() => mokksy.reset());
test.after(() => server.close());

test("upload", async () => {
  // [SRV-52]
// snips-start: ts_upload
await mokksy.register({
  method: "POST",
  path: "/upload",
  match: [
    { path: "/description", equals: "Mokksy upload" },
    { path: "/avatar/filename", equals: "photo.bin" },
    { path: "/avatar/contentType", equals: "application/octet-stream" },
    { path: "/avatar/text", equals: "expected" },
  ],
  respond: { kind: "raw", body: "file-upload-ok" },
});

const form = new FormData();
form.set("description", "Mokksy upload");
form.set("avatar", new File(["expected"], "photo.bin", { type: "application/octet-stream" }));
const response = await fetch(`${mokksy.baseUrl}/upload`, { method: "POST", body: form });
assert.match(await response.text(), /file-upload-ok/);
// snips-end: ts_upload
});

test("encoding", async () => {
  // [SRV-52, SRV-138]
// snips-start: ts_encoding
await mokksy.register({
  method: "POST",
  path: "/multipart-only",
  match: [
    { path: "header:content-type", contains: "multipart/form-data" },
    { path: "/key", equals: "value" },
  ],
  respond: { kind: "raw", body: "multipart-only-ok" },
});

const form = new FormData();
form.set("key", "value");
const url = `${mokksy.baseUrl}/multipart-only`;
assert.equal((await fetch(url, { method: "POST", body: form })).status, 200);
assert.equal((await fetch(url, { method: "POST", body: new URLSearchParams({ key: "value" }) })).status, 404);
// snips-end: ts_encoding
});

test("mixed", async () => {
  // [SRV-52, SRV-138]
// snips-start: ts_mixed
await mokksy.register({
  method: "POST",
  path: "/multipart-mixed",
  match: [
    { path: "header:content-type", contains: "multipart/mixed" },
    { path: "/metadata/contentType", equals: "application/json" },
    { path: "/metadata/text", contains: "Ktor logo" },
    { path: "/image/contentType", equals: "image/png" },
  ],
  respond: { kind: "raw", body: "multipart-mixed-ok" },
});
// snips-end: ts_mixed
  const part = (name: string, type: string, value: string) =>
    `--b\r\nContent-Disposition: form-data; name="${name}"\r\nContent-Type: ${type}\r\n\r\n${value}\r\n`;
  const response = await fetch(`${mokksy.baseUrl}/multipart-mixed`, {
    method: "POST",
    headers: { "content-type": "multipart/mixed; boundary=b" },
    body: part("metadata", "application/json", '{"title":"Ktor logo"}') + part("image", "image/png", "png") + "--b--\r\n",
  });
  assert.match(await response.text(), /multipart-mixed-ok/);
});
