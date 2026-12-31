package dev.mokksy.docs.ai

import dev.mokksy.a2a.client.A2AClientFactory
import dev.mokksy.a2a.models.ErrorCodes
import dev.mokksy.a2a.models.JsonRpcError
import dev.mokksy.a2a.models.Message
import dev.mokksy.a2a.models.Part
import dev.mokksy.a2a.models.Role
import dev.mokksy.a2a.models.SendMessageParams
import dev.mokksy.a2a.models.StreamResponse
import dev.mokksy.a2a.models.TaskState
import dev.mokksy.a2a.models.TaskStatus
import dev.mokksy.a2a.models.TaskStatusUpdateEvent
import dev.mokksy.docs.mokksy.sharedMokksy
import dev.mokksy.kotlin.client.a2a.A2aMock
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

class ProtocolExamplesKotlinTest {
    private val mokksy = sharedMokksy.scope()

    @AfterEach
    fun afterEach() {
        mokksy.close()
    }

    @Test
    fun `A2A`() {
        // [SRV-88, CLIENT-20]
        runBlocking {
// snips-start: kotlin_a2a_message
val a2a = A2aMock(mokksy)
// a2a.baseUrl() is the agent's URL

a2a.sendMessage() reply {
    message(Message("m-2", Role.AGENT, listOf(Part.text("Hello from the agent"))))
}

val client = A2AClientFactory.create(a2a.baseUrl())
val reply = client.sendMessage(
    SendMessageParams(Message("m-1", Role.USER, listOf(Part.text("Hi")))),
)
println(reply.result)
client.close()

a2a.verifyNoUnexpectedRequests()
// snips-end: kotlin_a2a_message

// snips-start: kotlin_a2a_card
a2a.agentCard() reply {
    card {
        name = "Test agent"
        url = a2a.baseUrl()
    }
}
// snips-end: kotlin_a2a_card

// snips-start: kotlin_a2a_errors
a2a.getTask() reply {
    error = JsonRpcError(ErrorCodes.TASK_NOT_FOUND, "Task not found")
}
// snips-end: kotlin_a2a_errors

// snips-start: kotlin_a2a_stream
a2a.sendMessageStreaming() reply {
    responseFlow = flowOf(
        StreamResponse.of(TaskStatusUpdateEvent("task-1", "ctx-1", TaskStatus(TaskState.TASK_STATE_WORKING))),
        StreamResponse.of(TaskStatusUpdateEvent("task-1", "ctx-1", TaskStatus(TaskState.TASK_STATE_COMPLETED))),
    )
    chunkDelay = 50.milliseconds
}
// snips-end: kotlin_a2a_stream
        }
    }

    @Test
    fun `MCP`() {
        // [CLIENT-20]
        runBlocking {
// snips-start: kotlin_mcp_stubs
mokksy.mcp { method = "tools/call"; toolName = "weather" }.replyToolText("Sunny")
mokksy.mcp { method = "tools/list" }.replyResult(mapOf("tools" to emptyList<Any>()))
mokksy.mcp { method = "resources/read"; resourceUri = "file:///x" }.replyRpcError(-32002, "Resource not found")
// snips-end: kotlin_mcp_stubs
        }
    }
}
