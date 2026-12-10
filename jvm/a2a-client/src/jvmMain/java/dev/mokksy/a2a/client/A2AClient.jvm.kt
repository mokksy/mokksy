package dev.mokksy.a2a.client

import dev.mokksy.aimocks.a2a.model.SendMessageParams
import dev.mokksy.aimocks.a2a.model.StreamResponse
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.jdk9.asPublisher
import java.util.concurrent.Executor
import java.util.concurrent.Flow

/**
 * Streams `SendStreamingMessage` events as a [Flow.Publisher] for Java callers.
 * The request is sent when a subscriber subscribes, so no event is missed; each subscription sends its own.
 */
@DelicateCoroutinesApi
@JvmOverloads
public fun A2AClient.sendStreamingMessageAsJavaFlow(
    params: SendMessageParams,
    executor: Executor,
    maxBufferCapacity: Int = 64,
): Flow.Publisher<StreamResponse> =
    sendStreamingMessage(params)
        .buffer(maxBufferCapacity)
        .asPublisher(executor.asCoroutineDispatcher())
