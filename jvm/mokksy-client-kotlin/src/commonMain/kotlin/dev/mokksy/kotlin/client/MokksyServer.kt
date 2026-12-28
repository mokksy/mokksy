package dev.mokksy.kotlin.client

import dev.mokksy.kotlin.client.a2a.A2AStub
import dev.mokksy.kotlin.client.anthropic.Anthropic
import dev.mokksy.kotlin.client.gemini.Gemini
import dev.mokksy.kotlin.client.mcp.McpStub
import dev.mokksy.kotlin.client.ollama.Ollama
import dev.mokksy.kotlin.client.openai.OpenAi
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.request.parameter
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.encodeURLParameter
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

private const val HEALTH_TIMEOUT_MS = 5_000L
private const val ADMIN_TIMEOUT_MS = 10_000L
private const val SCOPE_ID_RADIX = 36

/**
 * Control client for a running `mokksy`. All matching, streaming and journaling happen in the
 * server; this class registers stubs and reads the journal over HTTP.
 *
 * Use [connect] on any platform; on the JVM, `MokksyServer.start()` also launches a local server.
 *
 * ```kotlin
 * val mokksy = MokksyServer.connect("http://127.0.0.1:4242")
 * mokksy.openai().chat().userMessageContains("hi") responds { text = "Hello" }
 * ```
 *
 * Tests that share one server stay out of each other's way with a [scope] each.
 */
@Suppress("TooManyFunctions") // one factory per mocked API
public class MokksyServer private constructor(
    private val url: String,
    private val onClose: () -> Unit,
    /** `null` for the whole server. */
    private val scope: String?,
    private val http: HttpClient,
    private val ownsHttp: Boolean = true,
) : AutoCloseable {
    internal constructor(url: String, onClose: () -> Unit = {}) : this(
        url,
        onClose,
        null,
        HttpClient { install(HttpTimeout) { requestTimeoutMillis = ADMIN_TIMEOUT_MS } },
    )

    /** The whole server through the same client; [close] leaves both running. */
    internal fun sharedView(): MokksyServer = MokksyServer(url, {}, null, http, ownsHttp = false)

    /** Where to point the SDK under test, e.g. `http://127.0.0.1:54321`. */
    public fun baseUrl(): String = if (scope == null) url else "$url/__scope/$scope"

    /**
     * A private view of this server: its stubs answer only requests sent to its [baseUrl], and its request log,
     * verifications and [reset] cover only those. Stubs registered on the whole server still answer in every
     * scope, after the scope's own. [close] removes what the scope holds; in suspending code prefer [withScope].
     */
    public fun scope(): MokksyServer = MokksyServer(url, {}, Random.nextLong().toULong().toString(SCOPE_ID_RADIX), http)

    /**
     * Runs [block] with a new [scope] and removes the scope's stubs and requests afterwards.
     *
     * ```kotlin
     * mokksy.withScope { scope ->
     *     scope.openai().chat().replyText("Hello")
     *     // point the OpenAI SDK at "${scope.baseUrl()}/v1"
     *     scope.verifyNoUnexpectedRequests()
     * }
     * ```
     */
    public suspend fun <T> withScope(block: suspend (MokksyServer) -> T): T {
        val child = scope()
        try {
            return block(child)
        } finally {
            withContext(NonCancellable) { child.reset() }
        }
    }

    /**
     * Registers a stub given as JSON (see the server's stub schema).
     *
     * ```kotlin
     * val ping = mokksy.register("""{"method":"GET","path":"/ping","respond":{"kind":"raw","body":"pong"}}""")
     * // ...a client sends GET /ping and gets "pong"...
     * ping.verify(1)
     * ```
     *
     * @throws IllegalStateException with the server's answer if it rejects the stub
     */
    public suspend fun register(stubJson: String): RegisteredStub {
        val response = send(HttpMethod.Post, "/__mokksy/stubs", stubJson)
        val body = response.bodyAsText()
        check(response.status == HttpStatusCode.Created) { "Stub rejected: ${response.status.value} $body" }
        val id = Json.parseToJsonElement(body).jsonObject.getValue("id").jsonPrimitive.content
        val name = (Json.parseToJsonElement(stubJson).jsonObject["name"] as? JsonPrimitive)?.contentOrNull
        return RegisteredStub(this, id, name)
    }

    /** Matches an HTTP method and exact path, for example `stub(HttpStub.Method.GET, "/health").reply("ok")`. */
    public fun stub(method: HttpStub.Method, path: String): HttpStub = HttpStub(this, method, path)

    /** OpenAI stubs, for example `openai().chat().model("gpt-6-luna").replyText("Hi")`. */
    public fun openai(): OpenAi = OpenAi(this)

    /** Anthropic stubs, for example `anthropic().messages().replyText("Hi")`. */
    public fun anthropic(): Anthropic = Anthropic(this)

    /** Gemini stubs, for example `gemini().generate(path).replyText("Hi")`. */
    public fun gemini(): Gemini = Gemini(this)

    /** Ollama stubs, for example `ollama().generate().promptContains("joke").replyText("Knock knock")`. */
    public fun ollama(): Ollama = Ollama(this)

    /** A2A stubs on `POST <path>`; give each test its own path to share one server safely. */
    public fun a2a(path: String = "/"): A2AStub = A2AStub(this, path)

    public fun mcp(path: String = "/mcp"): McpStub = McpStub(this, path)

    /** Scripted or live stream at a concrete POST path. */
    public fun stream(path: String): StreamStub = StreamStub(this, path)

    /** Serves the agent card at `<prefix>/.well-known/agent-card.json`, answering after [delay]. */
    public suspend fun agentCard(
        prefix: String,
        cardJson: String,
        delay: Duration = Duration.ZERO,
    ): RegisteredStub =
        register(
            buildJsonObject {
                put("method", "GET")
                put("path", "$prefix/.well-known/agent-card.json")
                putJsonObject("respond") {
                    put("kind", "raw")
                    if (delay.inWholeMilliseconds != 0L) put("delayMs", delay.inWholeMilliseconds)
                    put("body", cardJson)
                }
            }.toString(),
        )

    /** Waits until a client has connected to the live stub at [path]; returns the handle that feeds it. */
    @Suppress("InjectDispatcher") // only leaves a test dispatcher's virtual clock
    public suspend fun awaitLiveStream(
        path: String,
        timeout: Duration,
    ): LiveStream =
        // real time even inside runTest, whose virtual clock would turn the polling into a busy loop
        withContext(Dispatchers.Default) {
            // bounds the requests too, not only the pauses between them
            checkNotNull(withTimeoutOrNull(timeout) { pollLiveStream(path) }) {
                "No live stream opened on $path within $timeout"
            }
        }

    private suspend fun pollLiveStream(path: String): LiveStream {
        val query = "/__mokksy/streams?path=${path.encodeURLParameter()}"
        while (true) {
            val open = Json.parseToJsonElement(send(HttpMethod.Get, query).bodyAsText()).jsonArray
            val match = open.firstOrNull()?.jsonObject
            if (match != null) return LiveStream(this, match.getValue("id").jsonPrimitive.content)
            delay(20.milliseconds)
        }
    }

    internal suspend fun streamCommand(
        id: String,
        commandJson: String,
    ) {
        val response = send(HttpMethod.Post, "/__mokksy/streams/${id.encodeURLParameter()}/commands", commandJson)
        check(response.status == HttpStatusCode.NoContent) {
            "Stream command rejected: ${response.status.value} ${response.bodyAsText()}"
        }
    }

    /** Removes one stub by the id returned from registration. */
    public suspend fun removeStub(id: String): Boolean =
        send(HttpMethod.Delete, "/__mokksy/stubs/${id.encodeURLParameter()}").status == HttpStatusCode.NoContent

    /** Clears all stubs and the journal, for every client of this server; on a [scope], only its own. */
    public suspend fun reset() {
        val response = send(HttpMethod.Post, "/__mokksy/reset")
        check(response.status.isSuccess()) { "Reset failed: ${response.status.value} ${response.bodyAsText()}" }
    }

    /**
     * Received requests the journal still holds, oldest first; on a [scope], only its own.
     *
     * @throws IllegalStateException if the server refuses
     */
    public suspend fun requests(): List<RecordedRequest> = journal("/__mokksy/requests")

    /**
     * Requests that matched no stub and are still in the journal, oldest first, each naming the stub that came closest.
     *
     * @throws IllegalStateException if the server refuses
     */
    public suspend fun unmatchedRequests(): List<RecordedRequest> = journal("/__mokksy/unmatched")

    /**
     * Fails with the unmatched requests and the conditions their closest stubs failed, if there are any; also fails
     * if the journal dropped unmatched requests to keep within its limits.
     */
    public suspend fun verifyNoUnexpectedRequests(): Unit = verifyNoUnmatched { true }

    /** Dropped entries have no path left to filter by, so they fail every [filter]. */
    internal suspend fun verifyNoUnmatched(filter: (RecordedRequest) -> Boolean) {
        val (all, note) = unmatchedWithNote()
        val unmatched = all.filter(filter)
        if (note.isNotEmpty() || unmatched.isNotEmpty()) {
            throw AssertionError("Unexpected requests:\n" + RecordedRequest.describeMisses(unmatched) + note)
        }
    }

    /** The unmatched requests, or those closest to [closestStubId], and a line on how many were dropped, if any. */
    internal suspend fun unmatchedWithNote(closestStubId: String? = null): Pair<List<RecordedRequest>, String> {
        val filter = closestStubId?.let { "?stub=${it.encodeURLParameter()}" }.orEmpty()
        val (response, body) = journalResponse("/__mokksy/unmatched$filter")
        val dropped = response.headers["mokksy-journal-dropped-unmatched"]
        val note = dropped?.let { "\n$it unmatched requests were dropped from the journal" }.orEmpty()
        return RecordedRequest.parse(body) to note
    }

    /** Fails if a registered stub has not matched any request since the journal was last cleared. */
    public suspend fun verifyNoUnmatchedStubs() {
        val response = send(HttpMethod.Get, "/__mokksy/stubs")
        val stubs = response.bodyAsText()
        if (response.status != HttpStatusCode.OK || "\"matchCount\":0" in stubs) {
            throw AssertionError("Unmatched stubs: $stubs")
        }
    }

    internal suspend fun countRequestsOf(stubId: String): Int =
        checkNotNull(requestsResponse(stubId).headers["x-mokksy-count"]) { "no x-mokksy-count header" }.toInt()

    internal suspend fun requestsOf(stubId: String): List<RecordedRequest> =
        RecordedRequest.parse(requestsResponse(stubId).bodyAsText())

    private suspend fun journal(path: String): List<RecordedRequest> = RecordedRequest.parse(journalResponse(path).second)

    private suspend fun journalResponse(path: String): Pair<HttpResponse, String> {
        val response = send(HttpMethod.Get, path)
        val body = response.bodyAsText()
        check(response.status == HttpStatusCode.OK) { "Cannot read $path: ${response.status.value} $body" }
        return response to body
    }

    private suspend fun requestsResponse(stubId: String): HttpResponse {
        val response = send(HttpMethod.Get, "/__mokksy/requests?stub=${stubId.encodeURLParameter()}")
        check(response.status == HttpStatusCode.OK) { "Cannot read requests: ${response.status.value}" }
        return response
    }

    /**
     * Releases the client, and stops the server if this client started it. On a [scope], only removes the scope's
     * stubs and requests, blocking until done.
     */
    override fun close() {
        if (scope != null) {
            runBlocking { reset() }
            return
        }
        if (ownsHttp) http.close()
        onClose()
    }

    private suspend fun send(
        method: HttpMethod,
        path: String,
        body: String? = null,
    ): HttpResponse =
        http.request(url + path) {
            this.method = method
            scope?.let { parameter("scope", it) }
            if (body != null) setBody(TextContent(body, ContentType.Application.Json))
        }

    public companion object {
        /** Connects to a server that is already running. [close] leaves it running. */
        public suspend fun connect(baseUrl: String): MokksyServer {
            // a relative URL would resolve against localhost and could hit an unrelated service
            val scheme = baseUrl.substringBefore("://", "").lowercase()
            val host = baseUrl.substringAfter("://", "").substringBefore('/').substringBefore(':')
            require(scheme in setOf("http", "https") && host.isNotBlank() && ' ' !in host) {
                "Not an absolute http(s) URL: '$baseUrl'"
            }
            val server = MokksyServer(baseUrl.trimEnd('/'))
            val failure = "Cannot reach mokksy at $baseUrl"
            var connected = false
            try {
                val status =
                    try {
                        server.http
                            .request("${server.url}/__mokksy/health") {
                                timeout { requestTimeoutMillis = HEALTH_TIMEOUT_MS }
                            }.status
                    } catch (e: CancellationException) {
                        throw e
                    } catch (
                        @Suppress("TooGenericExceptionCaught") e: Exception, // engines throw unrelated types
                    ) {
                        throw IllegalStateException(failure, e)
                    }
                check(status == HttpStatusCode.OK) { "$failure: health check returned ${status.value}" }
                connected = true
                return server
            } finally {
                // also covers cancellation
                if (!connected) server.close()
            }
        }
    }
}
