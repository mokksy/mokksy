// snips-start: ts_home_multipart_file_upload
import { MokksyClient, MokksyServer } from "@mokksy/mokksy";

const server = await MokksyServer.start();
const mokksy = new MokksyClient(server.baseUrl);

await mokksy.register({
  method: "POST",
  path: "/upload",
  match: [
    { path: "/description", equals: "Mokksy upload" },
    { path: "/avatar/filename", equals: "photo.bin" },
  ],
  respond: { kind: "raw", body: "file-upload-ok" },
});

const form = new FormData();
form.set("description", "Mokksy upload");
form.set("avatar", new Blob(["expected"]), "photo.bin");

const response = await fetch(`${mokksy.baseUrl}/upload`, {
  method: "POST", body: form,
});
console.log(await response.text()); // file-upload-ok
await server.close();
// snips-end: ts_home_multipart_file_upload
