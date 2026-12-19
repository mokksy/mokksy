package dev.mokksy.docs.mokksy.clients

import dev.mokksy.kotlin.client.StreamScript
import dev.mokksy.kotlin.client.MokksyServer
import dev.mokksy.kotlin.client.respondsError
import dev.mokksy.docs.mokksy.sharedMokksy
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

class ClientsKotlinTest {
// snips-start: clients_scope_kotlin
private val mokksy = sharedMokksy.scope()

@AfterEach
suspend fun afterEach() {
    try {
        mokksy.verifyNoUnexpectedRequests()
    } finally {
        mokksy.reset()
    }
}
// snips-end: clients_scope_kotlin

    @Test
    fun `first test runs`() {
        // [CLIENT-40]
        runBlocking { main() }
    }

    @Test
    fun `registers error, raw and stream stubs`() {
        // [CLIENT-22, CLIENT-60]
        runBlocking {
            errors()
            anyRequest()
            scriptedStream()
        }
    }

    private suspend fun errors() {
// snips-start: clients_errors_kotlin
mokksy.openai().chat().userMessageContains("boom") respondsError {
    status = 429
    body = """{"error":{"message":"Rate limit reached","type":"rate_limit_error"}}"""
}
// snips-end: clients_errors_kotlin
    }

    private suspend fun anyRequest() {
// snips-start: clients_raw_kotlin
mokksy.register("""{"method":"GET","path":"/ping","respond":{"kind":"raw","body":"pong"}}""")
// snips-end: clients_raw_kotlin
    }

    private suspend fun scriptedStream() {
// snips-start: clients_stream_kotlin
mokksy.stream("/events").replyScript(
    StreamScript()
        .chunk("hello")
        .error("upstream failed", 200.milliseconds)
        .abort(50.milliseconds),
)
// snips-end: clients_stream_kotlin
    }

    /** Compiled only: `awaitLiveStream` needs a client that is reading the stream. */
    private suspend fun liveStream() {
// snips-start: clients_live_kotlin
mokksy.stream("/live").replyLive()
// your client sends POST /live and starts reading, then:
val live = mokksy.awaitLiveStream("/live", 5.seconds)
live.chunk("hello")
live.close()
// snips-end: clients_live_kotlin
    }

    /** Compiled only: needs a server already listening on the documented port. */
    private suspend fun connectToRemoteServer() {
// snips-start: clients_remote_kotlin
val mokksy = MokksyServer.connect("http://127.0.0.1:4242")
// snips-end: clients_remote_kotlin
    }
}
