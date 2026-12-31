import type { MokksyScope } from "@mokksy/mokksy";
import assert from "node:assert/strict";
import { ClientFactory, type Client } from "@a2a-js/sdk/client";
import { Role, TaskState } from "@a2a-js/sdk";
import { TaskNotFoundError } from "@a2a-js/sdk/errors";
import { test } from "./mokksy.ts";

// The SDK rejects a reply or event whose JSON-RPC id differs from its request's, so a parsed result proves the id echo.
// Stubs are immutable on a shared server, so each test serves its own agent card and endpoint.
async function connect(mokksy: MokksyScope, binding = "JSONRPC", capabilities = {}) {
  const prefix = `/a2a-${crypto.randomUUID()}`;
  await mokksy.agentCard({
    name: "Joker", description: "tells jokes", version: "1.0.0",
    supportedInterfaces: [{ url: mokksy.baseUrl + prefix, protocolBinding: binding, protocolVersion: "1.0" }],
    capabilities: { streaming: true, pushNotifications: true, ...capabilities }, defaultInputModes: ["text/plain"], defaultOutputModes: ["text/plain"], skills: [],
  }, prefix);
  const client = await new ClientFactory().createFromUrl(`${mokksy.baseUrl}${prefix}/.well-known/agent-card.json`, "");
  return { client, a2a: (path = "") => mokksy.a2a(prefix + path) };
}

// SDK inputs use ts-proto oneofs; stubs are the wire's proto-JSON.
const userHi = { message: { messageId: "m-1", role: Role.ROLE_USER, parts: [{ content: { $case: "text" as const, value: "hi" } }] } } as Parameters<Client["sendMessage"]>[0];
const statusUpdate = (state: string) => ({ statusUpdate: { taskId: "t-1", contextId: "c-1", status: { state } } });
const streamEvents = [
  { task: { id: "t-1", contextId: "c-1", status: { state: "TASK_STATE_SUBMITTED" } } },
  statusUpdate("TASK_STATE_WORKING"),
  { artifactUpdate: { taskId: "t-1", contextId: "c-1", artifact: { artifactId: "a-1", parts: [{ text: "Knock knock" }] } } },
  statusUpdate("TASK_STATE_COMPLETED"),
];

test("sendMessage returns an agent message", async (mokksy) => {
  // [SRV-88, CLIENT-20]
  const { client, a2a } = await connect(mokksy);
  await a2a().method("SendMessage").replyResult({
    message: { messageId: "m-2", role: "ROLE_AGENT", parts: [{ text: "Why did the chicken cross the road?" }] },
  });

  const reply = await client.sendMessage(userHi);

  assert.ok("parts" in reply);
  assert.equal(reply.role, Role.ROLE_AGENT);
  assert.deepEqual(reply.parts[0].content, { $case: "text", value: "Why did the chicken cross the road?" });
});

test("sendMessage returns a completed task with an artifact", async (mokksy) => {
  // [SRV-88, CLIENT-20]
  const { client, a2a } = await connect(mokksy);
  await a2a().method("SendMessage").replyResult({
    task: {
      id: "t-1", contextId: "c-1", status: { state: "TASK_STATE_COMPLETED" },
      artifacts: [{ artifactId: "a-1", parts: [{ text: "Knock knock" }] }],
    },
  });

  const task = await client.sendMessage(userHi);

  assert.ok("status" in task);
  assert.equal(task.id, "t-1");
  assert.equal(task.status?.state, TaskState.TASK_STATE_COMPLETED);
  assert.deepEqual(task.artifacts[0].parts[0].content, { $case: "text", value: "Knock knock" });
});

test("getTask and cancelTask return the stubbed task", async (mokksy) => {
  // [SRV-88, CLIENT-20]
  const { client, a2a } = await connect(mokksy);
  await a2a().method("GetTask").body("/params/id", "t-1")
    .replyResult({ id: "t-1", contextId: "c-1", status: { state: "TASK_STATE_WORKING" } });
  await a2a().method("CancelTask").body("/params/id", "t-1")
    .replyResult({ id: "t-1", contextId: "c-1", status: { state: "TASK_STATE_CANCELED" } });

  const working = await client.getTask({ id: "t-1" } as Parameters<Client["getTask"]>[0]);
  const canceled = await client.cancelTask({ id: "t-1" } as Parameters<Client["cancelTask"]>[0]);

  assert.equal(working.id, "t-1");
  assert.equal(working.status?.state, TaskState.TASK_STATE_WORKING);
  assert.equal(canceled.status?.state, TaskState.TASK_STATE_CANCELED);
});

test("sendMessageStream yields the events in order", async (mokksy) => {
  // [SRV-88, CLIENT-20]
  const { client, a2a } = await connect(mokksy);
  await a2a().method("SendStreamingMessage").replyEvents(streamEvents);

  const events = [];
  for await (const event of client.sendMessageStream(userHi)) events.push(event);

  assert.deepEqual(events.map((e) => e.payload?.$case), ["task", "statusUpdate", "artifactUpdate", "statusUpdate"]);
  const last = events.at(-1)?.payload;
  assert.ok(last?.$case === "statusUpdate");
  assert.equal(last.value.status?.state, TaskState.TASK_STATE_COMPLETED);
});

test("sendMessageStream reads unwrapped events over HTTP+JSON", async (mokksy) => {
  // [SRV-89, CLIENT-20]
  const { client, a2a } = await connect(mokksy, "HTTP+JSON");
  await a2a("/message:stream").replyBareEvents(streamEvents);

  const events = [];
  for await (const event of client.sendMessageStream(userHi)) events.push(event);

  assert.deepEqual(events.map((e) => e.payload?.$case), ["task", "statusUpdate", "artifactUpdate", "statusUpdate"]);
});

test("sendMessageStream yields the events, then rejects with the stream error", async (mokksy) => {
  // [SRV-77, CLIENT-20]
  const { client, a2a } = await connect(mokksy);
  await a2a().method("SendStreamingMessage").replyEventsThenError(streamEvents.slice(0, 2), -32001, "Task vanished");

  const events: { payload?: { $case: string } }[] = [];
  await assert.rejects(
    async () => { for await (const event of client.sendMessageStream(userHi)) events.push(event); },
    (e: any) => e.cause instanceof TaskNotFoundError && e.cause.message.includes("Task vanished"),
  );
  assert.deepEqual(events.map((e) => e.payload?.$case), ["task", "statusUpdate"]);
});

test("a JSON-RPC error rejects with TaskNotFoundError", async (mokksy) => {
  // [SRV-88, CLIENT-20]
  const { client, a2a } = await connect(mokksy);
  await a2a().method("GetTask").replyRpcError(-32001, "Task not found");

  await assert.rejects(
    client.getTask({ id: "missing" } as Parameters<Client["getTask"]>[0]),
    (e) => e instanceof TaskNotFoundError && e.message.includes("Task not found"),
  );
});

test("a push notification config is created and read back", async (mokksy) => {
  // [SRV-88, CLIENT-20]
  const { client, a2a } = await connect(mokksy);
  const config = { taskId: "t-1", id: "cfg-1", url: "https://example.com/hook", token: "secret" };
  await a2a().method("CreateTaskPushNotificationConfig").body("/params/taskId", "t-1").replyResult(config);
  await a2a().method("GetTaskPushNotificationConfig").body("/params/id", "cfg-1").replyResult(config);

  const created = await client.createTaskPushNotificationConfig({ ...config, tenant: "", authentication: undefined });
  const fetched = await client.getTaskPushNotificationConfig({ taskId: "t-1", id: "cfg-1", tenant: "" });

  assert.equal(created.url, "https://example.com/hook");
  assert.equal(fetched.token, "secret");
});

test("resubscribeTask streams the stubbed task events", async (mokksy) => {
  // [SRV-88, CLIENT-20]
  const { client, a2a } = await connect(mokksy);
  await a2a().method("SubscribeToTask").body("/params/id", "t-1").replyEvents(streamEvents);

  const events = [];
  for await (const event of client.resubscribeTask({ tenant: "", id: "t-1" })) events.push(event);

  assert.deepEqual(events.map((e) => e.payload?.$case), ["task", "statusUpdate", "artifactUpdate", "statusUpdate"]);
  const last = events.at(-1)?.payload;
  assert.ok(last?.$case === "statusUpdate");
  assert.equal(last.value.status?.state, TaskState.TASK_STATE_COMPLETED);
});

test("listTasks returns the stubbed page", async (mokksy) => {
  // [SRV-88, CLIENT-20]
  const { client, a2a } = await connect(mokksy);
  await a2a().method("ListTasks").body("/params/contextId", "c-1").replyResult({
    tasks: [
      { id: "t-1", contextId: "c-1", status: { state: "TASK_STATE_WORKING" } },
      { id: "t-2", contextId: "c-1", status: { state: "TASK_STATE_COMPLETED" } },
    ],
    nextPageToken: "page-2", pageSize: 2, totalSize: 3,
  });

  const page = await client.listTasks({
    tenant: "", contextId: "c-1", status: TaskState.TASK_STATE_UNSPECIFIED, pageToken: "", statusTimestampAfter: undefined,
  });

  assert.deepEqual(page.tasks.map((t) => t.id), ["t-1", "t-2"]);
  assert.equal(page.tasks[1].status?.state, TaskState.TASK_STATE_COMPLETED);
  assert.equal(page.nextPageToken, "page-2");
  assert.deepEqual([page.pageSize, page.totalSize], [2, 3]);
});

test("a push notification config is listed, then deleted", async (mokksy) => {
  // [SRV-88, CLIENT-20]
  const { client, a2a } = await connect(mokksy);
  const config = { taskId: "t-1", id: "cfg-1", url: "https://example.com/hook", token: "secret" };
  await a2a().method("ListTaskPushNotificationConfigs").body("/params/taskId", "t-1")
    .replyResult({ configs: [config], nextPageToken: "" });
  const deleteStub = await a2a().method("DeleteTaskPushNotificationConfig")
    .body("/params/taskId", "t-1").body("/params/id", "cfg-1").replyResult({});

  const listed = await client.listTaskPushNotificationConfig({ tenant: "", taskId: "t-1", pageSize: 0, pageToken: "" });
  await client.deleteTaskPushNotificationConfig({ tenant: "", taskId: "t-1", id: "cfg-1" });

  assert.equal(await deleteStub.matchCount(), 1);
  assert.equal(listed.configs[0].id, "cfg-1");
  assert.equal(listed.configs[0].url, "https://example.com/hook");
});

// The client has no getExtendedAgentCard(); getAgentCard() fetches it only when the card sets capabilities.extendedAgentCard.
test("getAgentCard fetches the extended card when the card advertises it", async (mokksy) => {
  // [SRV-88, CLIENT-20]
  const { client, a2a } = await connect(mokksy, "JSONRPC", { extendedAgentCard: true });
  await a2a().method("GetExtendedAgentCard").replyResult({
    name: "Joker (extended)", description: "tells jokes", version: "1.0.0", supportedInterfaces: [],
    capabilities: { extendedAgentCard: true }, defaultInputModes: [], defaultOutputModes: [],
    skills: [{ id: "pun", name: "Puns", description: "wordplay", tags: [] }],
  });

  const card = await client.getAgentCard();

  assert.equal(card.name, "Joker (extended)");
  assert.equal(card.skills[0].id, "pun");
});
