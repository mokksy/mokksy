from collections.abc import Awaitable, Callable
from typing import Any
from uuid import uuid4

import pytest
from _helpers import SHORT_TIMEOUT, SLOW_REPLY, run_bounded
from a2a.client import Client, ClientConfig, ClientFactory
from a2a.client.errors import AgentCardResolutionError
from a2a.types.a2a_pb2 import (
    CancelTaskRequest,
    DeleteTaskPushNotificationConfigRequest,
    GetExtendedAgentCardRequest,
    GetTaskPushNotificationConfigRequest,
    GetTaskRequest,
    ListTaskPushNotificationConfigsRequest,
    ListTasksRequest,
    Message,
    Part,
    Role,
    SendMessageRequest,
    StreamResponse,
    SubscribeToTaskRequest,
    TaskPushNotificationConfig,
    TaskState,
)
from a2a.utils.errors import TaskNotFoundError

from mokksy import A2AStub, JsonValue, MokksyClient

JSONRPC = "JSONRPC"
HTTP_JSON = "HTTP+JSON"
TASK_NOT_FOUND = -32001
USER_HI = SendMessageRequest(message=Message(message_id="m-1", role=Role.ROLE_USER, parts=[Part(text="hi")]))
PUSH_CONFIG: dict[str, JsonValue] = {
    "taskId": "t-1",
    "id": "cfg-1",
    "url": "https://example.com/hook",
    "token": "secret",
}


def status_update(state: str) -> JsonValue:
    return {"statusUpdate": {"taskId": "t-1", "contextId": "c-1", "status": {"state": state}}}


STREAM_EVENTS: list[JsonValue] = [
    {"task": {"id": "t-1", "contextId": "c-1", "status": {"state": "TASK_STATE_SUBMITTED"}}},
    status_update("TASK_STATE_WORKING"),
    {
        "artifactUpdate": {
            "taskId": "t-1",
            "contextId": "c-1",
            "artifact": {"artifactId": "a-1", "parts": [{"text": "Knock knock"}]},
        }
    },
    status_update("TASK_STATE_COMPLETED"),
]
STREAM_KINDS = ["task", "status_update", "artifact_update", "status_update"]


def card(prefix: str, base_url: str, binding: str, **capabilities: bool) -> dict[str, JsonValue]:
    return {
        "name": "Joker",
        "description": "tells jokes",
        "version": "1.0.0",
        "supportedInterfaces": [{"url": base_url + prefix, "protocolBinding": binding, "protocolVersion": "1.0"}],
        "capabilities": {"streaming": True, "pushNotifications": True, **capabilities},
        "defaultInputModes": ["text/plain"],
        "defaultOutputModes": ["text/plain"],
        "skills": [],
    }


class Agent:
    """A mock A2A agent on its own path: stubs are immutable on a shared server, so each test serves its own card."""

    def __init__(self, mokksy: MokksyClient, binding: str = JSONRPC, **capabilities: bool) -> None:
        self.mokksy = mokksy
        self.binding = binding
        self.prefix = f"/a2a-{uuid4().hex}"
        mokksy.agent_card(card(self.prefix, mokksy.base_url, binding, **capabilities), prefix=self.prefix)

    def stub(self, path: str = "") -> A2AStub:
        return self.mokksy.a2a(self.prefix + path)

    def rpc(self, method: str) -> A2AStub:
        return self.stub().method(method)

    def call[T](self, scenario: Callable[[Client], Awaitable[T]], *, streaming: bool = True) -> T:
        """Runs the scenario against the SDK client resolved from this agent's card."""

        async def connected() -> T:
            config = ClientConfig(streaming=streaming, supported_protocol_bindings=[self.binding])
            client = await ClientFactory(config).create_from_url(f"{self.mokksy.base_url}{self.prefix}")
            try:
                return await scenario(client)
            finally:
                await client.close()

        return run_bounded(connected)


async def collect(events: Any) -> list[StreamResponse]:
    return [event async for event in events]


def kinds(events: list[StreamResponse]) -> list[str | None]:
    return [event.WhichOneof("payload") for event in events]


@pytest.fixture
def agent(mokksy: MokksyClient) -> Agent:
    return Agent(mokksy)


def test_send_message_returns_an_agent_message(agent: Agent) -> None:
    # [PY-70, SRV-88, CLIENT-20]
    stub = agent.rpc("SendMessage").reply_result(
        {
            "message": {
                "messageId": "m-2",
                "role": "ROLE_AGENT",
                "parts": [{"text": "Why did the chicken cross the road?"}],
            }
        }
    )

    [reply] = agent.call(lambda client: collect(client.send_message(USER_HI)), streaming=False)

    assert reply.WhichOneof("payload") == "message"
    assert reply.message.role == Role.ROLE_AGENT
    assert reply.message.parts[0].text == "Why did the chicken cross the road?"
    stub.verify(times=1)
    assert [r.body("/method") for r in stub.requests()] == ["SendMessage"]  # the A2A 1.0 wire method name


def test_send_message_returns_a_completed_task_with_an_artifact(agent: Agent) -> None:
    # [PY-70, SRV-88, CLIENT-20]
    stub = agent.rpc("SendMessage").reply_result(
        {
            "task": {
                "id": "t-1",
                "contextId": "c-1",
                "status": {"state": "TASK_STATE_COMPLETED"},
                "artifacts": [{"artifactId": "a-1", "parts": [{"text": "Knock knock"}]}],
            }
        }
    )

    [reply] = agent.call(lambda client: collect(client.send_message(USER_HI)), streaming=False)

    assert reply.WhichOneof("payload") == "task"
    assert reply.task.id == "t-1"
    assert reply.task.status.state == TaskState.TASK_STATE_COMPLETED
    assert reply.task.artifacts[0].parts[0].text == "Knock knock"
    stub.verify(times=1)


def test_get_task_and_cancel_task_return_the_stubbed_task(agent: Agent) -> None:
    # [PY-70, SRV-88, CLIENT-20]
    get = (
        agent.rpc("GetTask")
        .match_equals("/params/id", "t-1")
        .reply_result({"id": "t-1", "contextId": "c-1", "status": {"state": "TASK_STATE_WORKING"}})
    )
    cancel = (
        agent.rpc("CancelTask")
        .match_equals("/params/id", "t-1")
        .reply_result({"id": "t-1", "contextId": "c-1", "status": {"state": "TASK_STATE_CANCELED"}})
    )

    async def scenario(client: Client) -> tuple[Any, Any]:
        return await client.get_task(GetTaskRequest(id="t-1")), await client.cancel_task(CancelTaskRequest(id="t-1"))

    working, canceled = agent.call(scenario)

    assert working.id == "t-1"
    assert working.status.state == TaskState.TASK_STATE_WORKING
    assert canceled.status.state == TaskState.TASK_STATE_CANCELED
    get.verify(times=1)
    cancel.verify(times=1)


def test_send_message_stream_yields_the_events_in_order(agent: Agent) -> None:
    # [PY-70, SRV-88, CLIENT-20]
    stub = agent.rpc("SendStreamingMessage").reply_events(STREAM_EVENTS)

    events = agent.call(lambda client: collect(client.send_message(USER_HI)))

    assert kinds(events) == STREAM_KINDS
    assert events[-1].status_update.status.state == TaskState.TASK_STATE_COMPLETED
    stub.verify(times=1)


def test_send_message_stream_reads_unwrapped_events_over_http_json(mokksy: MokksyClient) -> None:
    # [PY-70, SRV-89, CLIENT-20]
    rest = Agent(mokksy, HTTP_JSON)
    stub = rest.stub("/message:stream").reply_bare_events(STREAM_EVENTS)

    events = rest.call(lambda client: collect(client.send_message(USER_HI)))

    assert kinds(events) == STREAM_KINDS
    stub.verify(times=1)


def test_send_message_stream_yields_the_events_then_raises_the_stream_error(agent: Agent) -> None:
    # [PY-70, SRV-77, CLIENT-20]
    stub = agent.rpc("SendStreamingMessage").reply_events_then_error(STREAM_EVENTS[:2], TASK_NOT_FOUND, "Task vanished")
    received: list[StreamResponse] = []

    async def scenario(client: Client) -> None:
        async for event in client.send_message(USER_HI):
            received.append(event)

    with pytest.raises(TaskNotFoundError, match="Task vanished"):
        agent.call(scenario)

    assert kinds(received) == STREAM_KINDS[:2]
    stub.verify(times=1)


def test_a_json_rpc_error_raises_task_not_found(agent: Agent) -> None:
    # [PY-70, SRV-88, CLIENT-20]
    stub = agent.rpc("GetTask").reply_rpc_error(TASK_NOT_FOUND, "Task not found")

    with pytest.raises(TaskNotFoundError, match="Task not found"):
        agent.call(lambda client: client.get_task(GetTaskRequest(id="missing")))

    stub.verify(times=1)


def test_a_push_notification_config_is_created_and_read_back(agent: Agent) -> None:
    # [PY-70, SRV-88, CLIENT-20]
    create = (
        agent.rpc("CreateTaskPushNotificationConfig").match_equals("/params/taskId", "t-1").reply_result(PUSH_CONFIG)
    )
    get = agent.rpc("GetTaskPushNotificationConfig").match_equals("/params/id", "cfg-1").reply_result(PUSH_CONFIG)

    async def scenario(client: Client) -> tuple[TaskPushNotificationConfig, TaskPushNotificationConfig]:
        created = await client.create_task_push_notification_config(
            TaskPushNotificationConfig(task_id="t-1", id="cfg-1", url="https://example.com/hook", token="secret")
        )
        fetched = await client.get_task_push_notification_config(
            GetTaskPushNotificationConfigRequest(task_id="t-1", id="cfg-1")
        )
        return created, fetched

    created, fetched = agent.call(scenario)

    assert created.url == "https://example.com/hook"
    assert fetched.token == "secret"
    create.verify(times=1)
    get.verify(times=1)


def test_subscribe_streams_the_stubbed_task_events(agent: Agent) -> None:
    # [PY-70, SRV-88, CLIENT-20]
    stub = agent.rpc("SubscribeToTask").match_equals("/params/id", "t-1").reply_events(STREAM_EVENTS)

    events = agent.call(lambda client: collect(client.subscribe(SubscribeToTaskRequest(id="t-1"))))

    assert kinds(events) == STREAM_KINDS
    assert events[-1].status_update.status.state == TaskState.TASK_STATE_COMPLETED
    stub.verify(times=1)


def test_list_tasks_returns_the_stubbed_page(agent: Agent) -> None:
    # [PY-70, SRV-88, CLIENT-20]
    stub = (
        agent.rpc("ListTasks")
        .match_equals("/params/contextId", "c-1")
        .reply_result(
            {
                "tasks": [
                    {"id": "t-1", "contextId": "c-1", "status": {"state": "TASK_STATE_WORKING"}},
                    {"id": "t-2", "contextId": "c-1", "status": {"state": "TASK_STATE_COMPLETED"}},
                ],
                "nextPageToken": "page-2",
                "pageSize": 2,
                "totalSize": 3,
            }
        )
    )

    page = agent.call(lambda client: client.list_tasks(ListTasksRequest(context_id="c-1")))

    assert [t.id for t in page.tasks] == ["t-1", "t-2"]
    assert page.tasks[1].status.state == TaskState.TASK_STATE_COMPLETED
    assert page.next_page_token == "page-2"
    assert (page.page_size, page.total_size) == (2, 3)
    stub.verify(times=1)


def test_a_push_notification_config_is_listed_then_deleted(agent: Agent) -> None:
    # [PY-70, SRV-88, CLIENT-20]
    listing = (
        agent.rpc("ListTaskPushNotificationConfigs")
        .match_equals("/params/taskId", "t-1")
        .reply_result({"configs": [PUSH_CONFIG], "nextPageToken": ""})
    )
    delete = (
        agent.rpc("DeleteTaskPushNotificationConfig")
        .match_equals("/params/taskId", "t-1")
        .match_equals("/params/id", "cfg-1")
        .reply_result({})
    )

    async def scenario(client: Client) -> Any:
        listed = await client.list_task_push_notification_configs(ListTaskPushNotificationConfigsRequest(task_id="t-1"))
        await client.delete_task_push_notification_config(
            DeleteTaskPushNotificationConfigRequest(task_id="t-1", id="cfg-1")
        )
        return listed

    listed = agent.call(scenario)

    listing.verify(times=1)
    delete.verify(times=1)
    assert listed.configs[0].id == "cfg-1"
    assert listed.configs[0].url == "https://example.com/hook"


# The SDK fetches the extended card only when the served card sets capabilities.extendedAgentCard.
def test_get_extended_agent_card_fetches_the_extended_card_when_the_card_advertises_it(mokksy: MokksyClient) -> None:
    # [PY-70, SRV-88, CLIENT-20]
    extended = Agent(mokksy, extendedAgentCard=True)
    stub = extended.rpc("GetExtendedAgentCard").reply_result(
        {
            "name": "Joker (extended)",
            "description": "tells jokes",
            "version": "1.0.0",
            "supportedInterfaces": [],
            "capabilities": {"extendedAgentCard": True},
            "defaultInputModes": [],
            "defaultOutputModes": [],
            "skills": [{"id": "pun", "name": "Puns", "description": "wordplay", "tags": []}],
        }
    )

    served = extended.call(lambda client: client.get_extended_agent_card(GetExtendedAgentCardRequest()))

    assert served.name == "Joker (extended)"
    assert served.skills[0].id == "pun"
    stub.verify(times=1)


def test_a_delayed_agent_card_outlasts_a_short_client_timeout(mokksy: MokksyClient) -> None:
    # [PY-70, CLIENT-25, SRV-70, CLIENT-20]
    prefix = f"/a2a-{uuid4().hex}"
    stub = mokksy.agent_card(card(prefix, mokksy.base_url, JSONRPC), prefix=prefix, delay=SLOW_REPLY)

    async def resolve(timeout: float) -> Client:
        client = await ClientFactory(ClientConfig(supported_protocol_bindings=[JSONRPC])).create_from_url(
            f"{mokksy.base_url}{prefix}", resolver_http_kwargs={"timeout": timeout}
        )
        await client.close()
        return client

    with pytest.raises(AgentCardResolutionError) as raised:
        run_bounded(lambda: resolve(SHORT_TIMEOUT))
    run_bounded(lambda: resolve(3.0))

    assert raised.value.status_code is None  # a network failure, not an HTTP status
    assert stub.match_count() == 2
