package dev.mokksy.aimocks.a2a.model

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ModelSerializationTest {
    private val json = Json { encodeDefaults = false }

    @Test
    fun `Part has no kind discriminator`() {
        assertEquals("""{"text":"Hello"}""", json.encodeToString(Part.text("Hello")))
    }

    @Test
    fun `Part rejects several content members`() {
        assertFailsWith<IllegalArgumentException> { Part(text = "a", url = "b") }
    }

    @Test
    fun `Message uses ROLE enum names`() {
        val m = Message("m1", Role.USER, listOf(Part.text("hi")))
        assertEquals("""{"messageId":"m1","role":"ROLE_USER","parts":[{"text":"hi"}]}""", json.encodeToString(m))
    }

    @Test
    fun `Task decodes the spec example`() {
        val task =
            json.decodeFromString<Task>(
                """
                {"id":"t","contextId":"c",
                 "status":{"state":"TASK_STATE_COMPLETED","timestamp":"2024-03-15T10:15:00Z"}}
                """.trimIndent(),
            )
        assertEquals(TaskState.TASK_STATE_COMPLETED, task.status.state)
    }

    @Test
    fun `StreamResponse carries exactly the member that is set`() {
        val event = StreamResponse.of(TaskStatusUpdateEvent("t", "c", TaskStatus(TaskState.TASK_STATE_WORKING)))
        assertEquals(
            """{"statusUpdate":{"taskId":"t","contextId":"c","status":{"state":"TASK_STATE_WORKING"}}}""",
            json.encodeToString(event),
        )
    }

    @Test
    fun `JSON-RPC request carries the 2_0 envelope`() {
        val req = JsonRpcRequest(method = Methods.GET_TASK, params = GetTaskParams("t", 2), id = JsonPrimitive(2))
        assertEquals(
            """{"method":"GetTask","params":{"id":"t","historyLength":2},"id":2,"jsonrpc":"2.0"}""",
            Json.encodeToString(req),
        )
    }
}
