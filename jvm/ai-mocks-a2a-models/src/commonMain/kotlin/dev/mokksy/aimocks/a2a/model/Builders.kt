package dev.mokksy.aimocks.a2a.model

import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.serialization.json.JsonObject

// Minimal type-safe builders for the Kotlin DSL: `task { id = ...; status { state = ... } }`.

public class PartBuilder {
    public var text: String? = null
    public var url: String? = null
    public var mediaType: String? = null
    public var filename: String? = null

    public fun build(): Part = Part(text = text, url = url, mediaType = mediaType, filename = filename)
}

public fun textPart(block: PartBuilder.() -> Unit): Part = PartBuilder().apply(block).build()

@OptIn(ExperimentalUuidApi::class)
public class MessageBuilder {
    public var messageId: String = "msg-${Uuid.random()}"
    public var role: Role = Role.AGENT
    public var contextId: String? = null
    public var taskId: String? = null
    public val parts: MutableList<Part> = mutableListOf()
    public var metadata: JsonObject? = null

    public fun build(): Message = Message(messageId, role, parts.toList(), contextId, taskId, metadata)
}

public fun message(block: MessageBuilder.() -> Unit): Message = MessageBuilder().apply(block).build()

public class StatusBuilder {
    public var state: TaskState = TaskState.TASK_STATE_WORKING
    public var message: Message? = null
    public var timestamp: String? = null

    public fun build(): TaskStatus = TaskStatus(state, message, timestamp)
}

public fun taskStatus(block: StatusBuilder.() -> Unit): TaskStatus = StatusBuilder().apply(block).build()

@OptIn(ExperimentalUuidApi::class)
public class ArtifactBuilder {
    public var artifactId: String = "art-${Uuid.random()}"
    public var name: String? = null
    public var description: String? = null
    public val parts: MutableList<Part> = mutableListOf()

    public fun build(): Artifact = Artifact(artifactId, parts.toList(), name, description)
}

public fun artifact(block: ArtifactBuilder.() -> Unit): Artifact = ArtifactBuilder().apply(block).build()

@OptIn(ExperimentalUuidApi::class)
public class TaskBuilder {
    public var id: String = "task-${Uuid.random()}"
    public var contextId: String = "ctx-${Uuid.random()}"
    public var status: TaskStatus = TaskStatus(TaskState.TASK_STATE_SUBMITTED)
    public val artifacts: MutableList<Artifact> = mutableListOf()
    public val history: MutableList<Message> = mutableListOf()

    public fun status(block: StatusBuilder.() -> Unit) {
        status = taskStatus(block)
    }

    public fun build(): Task =
        Task(id, contextId, status, artifacts.takeIf { it.isNotEmpty() }, history.takeIf { it.isNotEmpty() })
}

public fun task(block: TaskBuilder.() -> Unit): Task = TaskBuilder().apply(block).build()

public class PushConfigBuilder {
    public var taskId: String = ""
    public var id: String? = null
    public var url: String = ""
    public var token: String? = null

    public fun build(): TaskPushNotificationConfig = TaskPushNotificationConfig(taskId, url, id, token)
}

public class AgentCardBuilder {
    public var name: String = ""
    public var description: String = ""
    public var version: String = "1.0.0"
    public var url: String = ""
    public var streaming: Boolean? = null
    public var pushNotifications: Boolean? = null
    public var extendedAgentCard: Boolean? = null
    public var defaultInputModes: List<String> = listOf("text/plain")
    public var defaultOutputModes: List<String> = listOf("text/plain")
    public val skills: MutableList<AgentSkill> = mutableListOf()

    public fun skill(
        id: String,
        name: String,
        description: String,
        vararg tags: String,
    ) {
        skills += AgentSkill(id, name, description, tags.toList())
    }

    public fun build(): AgentCard =
        AgentCard(
            name = name,
            description = description,
            version = version,
            supportedInterfaces = listOf(AgentInterface(url)),
            capabilities = AgentCapabilities(streaming, pushNotifications, extendedAgentCard),
            defaultInputModes = defaultInputModes,
            defaultOutputModes = defaultOutputModes,
            skills = skills.toList(),
        )
}
