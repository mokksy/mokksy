package dev.mokksy.kotlin.client

import dev.mokksy.kotlin.client.a2a.A2AStub
import dev.mokksy.kotlin.client.a2a.A2aSpec
import dev.mokksy.kotlin.client.anthropic.Anthropic
import dev.mokksy.kotlin.client.gemini.Gemini
import dev.mokksy.kotlin.client.mcp.McpSpec
import dev.mokksy.kotlin.client.mcp.McpStub
import dev.mokksy.kotlin.client.ollama.Ollama
import dev.mokksy.kotlin.client.openai.OpenAi
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpTimeoutConfig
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
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.long
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private const val HEALTH_TIMEOUT_MS = 5_000L
private const val ADMIN_TIMEOUT_MS = 10_000L
private const val SCOPE_ID_RADIX = 36
private const val LATEST_EVENTS_SHOWN = 10

/** Marks the requests of a waiting check. */
private object Waiting : AbstractCoroutineContextElement(WaitingKey)

private object WaitingKey : CoroutineContext.Key<Waiting>

/** How long a waiting check without an explicit timeout waits. */
internal val DEFAULT_AWAIT: Duration = 5.seconds

/**
 * Control client for a running `mokksy`. All matching, streaming and journaling happen in the server; this class
 * registers stubs and reads the journal over HTTP. It is a [Mokksy], the whole server, or a [MokksyScope], a private
 * view of it.
 *
 * Use [Mokksy.connect] on any platform; on the JVM, `Mokksy.start()` also launches a local server.
 *
 * ```kotlin
 * val mokksy = Mokksy.connect("http://127.0.0.1:4242")
 * mokksy.openai.chat { userMessageContains("hi") } replyText "Hello"
 * ```
 *
 * Tests that share one server stay out of each other's way with a [Mokksy.scope] each.
 */
@Suppress("TooManyFunctions") // one factory per mocked API
public sealed class MokksyClient(
    internal val url: String,
    /** `null` for the whole server. */
    internal val scope: String?,
    internal val http: HttpClient,
) : AutoCloseable {
    /** The WebSocket connections [awaitWebSocket] has returned. */
    private val handedOut = mutableSetOf<String>()
    private val handOut = Mutex()

    /** Only a scope fails on builders that were neither extended nor answered. */
    internal open fun track(stub: Stub<*, *>) {
        // nothing to track on the whole server
    }

    internal open fun untrack(stub: Stub<*, *>) {
        // nothing to track on the whole server
    }

    /** Where to point the SDK under test, e.g. `http://127.0.0.1:54321`. */
    public fun baseUrl(): String = if (scope == null) url else "$url/__scope/$scope"

    /**
     * Registers a stub given as JSON (see the server's stub schema).
     *
     * ```kotlin
     * val ping = mokksy.register("""{"method":"GET","path":"/ping","reply":{"kind":"raw","body":"pong"}}""")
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

    /** A `GET` stub at the exact [path], for example `get("/health") replyText "ok"`. */
    public fun get(path: String): HttpStub = HttpStub(this, "GET", path)

    public fun get(
        path: String,
        block: RequestSpec.() -> Unit,
    ): HttpStub = get(path)(block)

    public fun post(path: String): HttpStub = HttpStub(this, "POST", path)

    public fun post(
        path: String,
        block: RequestSpec.() -> Unit,
    ): HttpStub = post(path)(block)

    public fun put(path: String): HttpStub = HttpStub(this, "PUT", path)

    public fun put(
        path: String,
        block: RequestSpec.() -> Unit,
    ): HttpStub = put(path)(block)

    public fun patch(path: String): HttpStub = HttpStub(this, "PATCH", path)

    public fun patch(
        path: String,
        block: RequestSpec.() -> Unit,
    ): HttpStub = patch(path)(block)

    public fun delete(path: String): HttpStub = HttpStub(this, "DELETE", path)

    public fun delete(
        path: String,
        block: RequestSpec.() -> Unit,
    ): HttpStub = delete(path)(block)

    public fun head(path: String): HttpStub = HttpStub(this, "HEAD", path)

    public fun head(
        path: String,
        block: RequestSpec.() -> Unit,
    ): HttpStub = head(path)(block)

    public fun options(path: String): HttpStub = HttpStub(this, "OPTIONS", path)

    public fun options(
        path: String,
        block: RequestSpec.() -> Unit,
    ): HttpStub = options(path)(block)

    /** OpenAI stubs, for example `openai.chat { model = "gpt-6-luna" } replyText "Hi"`. */
    public val openai: OpenAi get() = OpenAi(this)

    /** Anthropic stubs, for example `anthropic.messages() replyText "Hi"`. */
    public val anthropic: Anthropic get() = Anthropic(this)

    /** Gemini stubs, for example `gemini.generateContent() replyText "Hi"`. */
    public val gemini: Gemini get() = Gemini(this, "", "v1")

    /** Ollama stubs, for example `ollama.generate { promptContains("joke") } replyText "Knock knock"`. */
    public val ollama: Ollama get() = Ollama(this)

    /** A2A stubs on `POST /`. */
    public fun a2a(): A2AStub = a2a("/")

    /** A2A stubs on `POST <path>`; give each test its own path to share one server safely. */
    public fun a2a(path: String): A2AStub = A2AStub(this, path)

    public fun a2a(block: A2aSpec.() -> Unit): A2AStub = a2a()(block)

    public fun a2a(
        path: String,
        block: A2aSpec.() -> Unit,
    ): A2AStub = a2a(path)(block)

    /** MCP stubs on `POST /mcp`. */
    public fun mcp(): McpStub = mcp("/mcp")

    public fun mcp(path: String): McpStub = McpStub(this, path)

    public fun mcp(block: McpSpec.() -> Unit): McpStub = mcp()(block)

    public fun mcp(
        path: String,
        block: McpSpec.() -> Unit,
    ): McpStub = mcp(path)(block)

    /** Scripted or live stream at a concrete POST path. */
    public fun stream(path: String): StreamStub = StreamStub(this, path)

    public fun stream(
        path: String,
        block: RequestSpec.() -> Unit,
    ): StreamStub = stream(path)(block)

    /**
     * Serves the agent card at `/.well-known/agent-card.json`. The card is a native value that becomes a JSON object,
     * such as a `Map` or a `JsonObject`, not JSON text.
     */
    public suspend fun agentCard(card: Any): RegisteredStub = agentCard("", card) {}

    /** As [agentCard], with options such as the delay. */
    public suspend fun agentCard(
        card: Any,
        block: ReplyOptions.() -> Unit,
    ): RegisteredStub = agentCard("", card, block)

    /** Serves the agent card at `<prefix>/.well-known/agent-card.json`. */
    public suspend fun agentCard(
        prefix: String,
        card: Any,
    ): RegisteredStub = agentCard(prefix, card) {}

    /** As [agentCard], with options such as the delay. */
    public suspend fun agentCard(
        prefix: String,
        card: Any,
        block: ReplyOptions.() -> Unit,
    ): RegisteredStub {
        val options = ReplyOptions().apply(block)
        val json = jsonOf(card)
        require(json is JsonObject) { "agentCard takes a native object such as a Map, not JSON text or $json" }
        return register(
            buildJsonObject {
                put("method", "GET")
                put("path", "$prefix/.well-known/agent-card.json")
                putJsonObject("reply") {
                    put("kind", "raw")
                    putMillis("delayMs", options.delay)
                    put("body", json.toString())
                }
            }.toString(),
        )
    }

    /** A WebSocket endpoint, e.g. `webSocket("/realtime").onOpen().reply(script)`. */
    public fun webSocket(path: String): WebSocketStub = WebSocketStub(this, path)

    public fun webSocket(
        path: String,
        block: RequestSpec.() -> Unit,
    ): WebSocketStub = webSocket(path)(block)

    /** Waits until a client has connected to the live stub at [path]; returns the handle that feeds it. */
    public suspend fun awaitLiveStream(
        path: String,
        timeout: Duration,
    ): LiveStream = LiveStream(this, awaitStream(path, timeout, webSocket = false, "live stream"))

    /**
     * Waits until a WebSocket is open on [path]; returns the connection, to send to it and await its messages.
     * This client returns each connection once, the oldest open one first. A client of the whole server also gets
     * the connections of every [Mokksy.scope].
     * Only connections still open are seen, not one that has already closed.
     *
     * ```kotlin
     * val connection = mokksy.awaitWebSocket("/realtime", 5.seconds)
     * ```
     */
    public suspend fun awaitWebSocket(
        path: String,
        timeout: Duration,
    ): WebSocketConnection = WebSocketConnection(this, awaitStream(path, timeout, webSocket = true, "WebSocket"))

    @Suppress("InjectDispatcher") // only leaves a test dispatcher's virtual clock
    private suspend fun awaitStream(
        path: String,
        timeout: Duration,
        webSocket: Boolean,
        what: String,
    ): String {
        require(!timeout.isNegative()) { "timeout must not be negative, got $timeout" }
        var claimed: String? = null
        var delivered = false
        try {
            // real time even inside runTest, whose virtual clock would turn the polling into a busy loop
            val id =
                withContext(Dispatchers.Default) {
                    // bounds the requests too, not only the pauses between them
                    checkNotNull(withTimeoutOrNull(timeout) { pollStream(path, webSocket) { claimed = it } }) {
                        "No $what opened on $path within $timeout"
                    }
                }
            delivered = true
            return id
        } finally {
            // cancellation or the timeout can strike after the claim: give back what the caller never received
            val lost = claimed.takeUnless { delivered }
            if (lost != null) withContext(NonCancellable) { handOut.withLock { handedOut.remove(lost) } }
        }
    }

    private suspend fun pollStream(
        path: String,
        webSocket: Boolean,
        claim: (String) -> Unit,
    ): String {
        val query = "/__mokksy/streams?path=${path.encodeURLParameter()}"
        while (true) {
            val response = send(HttpMethod.Get, query)
            val body = response.bodyAsText()
            check(response.status == HttpStatusCode.OK) { "Cannot list streams: ${response.status.value} $body" }
            val open = Json.parseToJsonElement(body).jsonArray
            // only a WebSocket is listed with a kind
            for (stream in open.map { it.jsonObject }) {
                if (("kind" in stream) != webSocket) continue
                val id = stream.getValue("id").jsonPrimitive.content
                if (!webSocket || handOut.withLock { handedOut.add(id).also { if (it) claim(id) } }) return id
            }
            delay(20.milliseconds)
        }
    }

    /** The events the journal still holds that meet the query, oldest first. */
    public suspend fun <E : Event> events(query: EventQuery<E>): List<E> = queryEvents(query, query.afterSeq, 0).events

    /**
     * The first event that meets the query, waiting for it to happen.
     *
     * ```kotlin
     * val event = mokksy.awaitEvent(EventQuery.request("/payments"))
     * event.request.body("/amount")
     * ```
     *
     * @throws AssertionError listing the latest events when the timeout passes
     */
    public suspend fun <E : Event> awaitEvent(query: EventQuery<E>): E = awaitEvent(query, DEFAULT_AWAIT)

    public suspend fun <E : Event> awaitEvent(
        query: EventQuery<E>,
        timeout: Duration,
    ): E = awaitEvents(query, 1, timeout).first()

    /**
     * The first [count] events that meet the query, oldest first, waiting for them to happen.
     *
     * ```kotlin
     * val attempts = mokksy.awaitEvents(EventQuery.request("/payments"), 3, 10.seconds)
     * ```
     *
     * @throws IllegalArgumentException if [count] is not positive
     * @throws AssertionError listing the latest events when the timeout passes
     */
    public suspend fun <E : Event> awaitEvents(
        query: EventQuery<E>,
        count: Int,
    ): List<E> = awaitEvents(query, count, DEFAULT_AWAIT)

    public suspend fun <E : Event> awaitEvents(
        query: EventQuery<E>,
        count: Int,
        timeout: Duration,
    ): List<E> {
        require(count >= 1) { "count must be positive, got $count" }
        require(!timeout.isNegative()) { "timeout must not be negative, got $timeout" }
        val found = poll(query, count, timeout, stopOnDrop = false)
        val size = found.events.size
        if (size < count) {
            val what = if (count == 1) "No event $query" else "Found $size of $count events $query"
            throw AssertionError("$what within $timeout; ${latestEvents()}${found.note}")
        }
        return found.events.take(count)
    }

    /**
     * Checks how many events meet the query.
     *
     * @throws AssertionError on another count, or if events that could meet the query were dropped from the journal
     */
    public suspend fun verifyEvents(
        query: EventQuery<*>,
        times: Int,
    ) {
        require(times >= 0) { "times must be non-negative, got $times" }
        val found = queryEvents(query, query.afterSeq, 0)
        val actual = found.events.size
        if (actual != times || found.note.isNotEmpty()) {
            throw AssertionError("Events $query: expected $times, found $actual${lines(found.events)}${found.note}")
        }
    }

    /**
     * Checks that no event meets the query, now or within [during].
     *
     * @throws AssertionError if one does, or if events that could meet the query were dropped from the journal
     */
    public suspend fun verifyNoEvents(
        query: EventQuery<*>,
        during: Duration,
    ) {
        require(!during.isNegative()) { "during must not be negative, got $during" }
        val found = poll(query, 1, during, stopOnDrop = true)
        if (found.events.isNotEmpty() || found.note.isNotEmpty()) {
            throw AssertionError("Expected no event $query${lines(found.events)}${found.note}")
        }
    }

    /**
     * Checks that each query has an event recorded after the one matched by the previous query. Other events in
     * between are allowed.
     *
     * ```kotlin
     * mokksy.verifyOrder(EventQuery.request("/authorize"), EventQuery.request("/capture"))
     * ```
     *
     * @throws AssertionError naming the first query without such an event
     */
    public suspend fun verifyOrder(vararg queries: EventQuery<*>) {
        inOrder(queries.asList(), Duration.ZERO)
    }

    /**
     * As [verifyOrder], waiting for events that have not happened yet. All queries share the one [timeout].
     *
     * ```kotlin
     * val (request, webhook, reply) =
     *     mokksy.awaitOrder(
     *         EventQuery.request("/payments"),
     *         EventQuery.webhook(),
     *         EventQuery.webhookReply(),
     *     )
     * ```
     *
     * @return the matched events, one per query
     * @throws AssertionError naming the first query without such an event when the timeout passes
     */
    public suspend fun awaitOrder(vararg queries: EventQuery<*>): List<Event> = awaitOrder(DEFAULT_AWAIT, *queries)

    /** As [awaitOrder], with another timeout. */
    public suspend fun awaitOrder(
        timeout: Duration,
        vararg queries: EventQuery<*>,
    ): List<Event> {
        require(!timeout.isNegative()) { "timeout must not be negative, got $timeout" }
        return inOrder(queries.asList(), timeout)
    }

    private suspend fun inOrder(
        queries: List<EventQuery<*>>,
        timeout: Duration,
    ): List<Event> {
        val start = TimeSource.Monotonic.markNow()
        val matched = mutableListOf<Event>()
        for (query in queries) {
            val seq = matched.lastOrNull()?.seq ?: 0L
            // negative once over: the requests of all queries share the one second of grace
            val left = timeout - start.elapsedNow()
            val next = query.after(maxOf(seq, query.afterSeq))
            // not waiting: the request gets the client's usual time, not that of an elapsed wait
            val found =
                if (timeout == Duration.ZERO) {
                    queryEvents(next, next.afterSeq, 1)
                } else {
                    poll(next, 1, left, stopOnDrop = false)
                }
            matched += found.events.firstOrNull() ?: run {
                val after = if (seq == 0L) "" else " after #$seq"
                val within = if (timeout == Duration.ZERO) "" else " within $timeout"
                val unknown = if (found.note.isEmpty()) "" else "${found.note}, so the result is unknown"
                throw AssertionError("No event $query$after$within; ${latestEvents()}$unknown")
            }
        }
        return matched
    }

    /** Events, the journal's newest `seq`, and a line on dropped events, empty if none. */
    private class Found<E : Event>(
        val events: List<E>,
        val lastSeq: Long,
        val note: String,
    )

    private suspend fun <E : Event> queryEvents(
        query: EventQuery<E>,
        after: Long,
        limit: Int,
    ): Found<E> {
        val response = send(HttpMethod.Post, "/__mokksy/events/query", query.toJson(after, limit))
        val body = response.bodyAsText()
        check(response.status == HttpStatusCode.OK) { "Cannot query events: ${response.status.value} $body" }
        val note =
            response.headers["mokksy-journal-dropped-through"]
                ?.let { "\nEvents up to #$it were dropped from the journal" }
                .orEmpty()
        val lastSeq = checkNotNull(response.headers["mokksy-journal-last-seq"]) { "no last-seq header" }.toLong()
        return Found(query.filter(Event.parse(body)), lastSeq, note)
    }

    /**
     * Queries until [count] events meet the query or [timeout] passed before the last query; with [stopOnDrop],
     * also until events are dropped.
     */
    @Suppress("InjectDispatcher") // only leaves a test dispatcher's virtual clock
    private suspend fun <E : Event> poll(
        query: EventQuery<E>,
        count: Int,
        timeout: Duration,
        stopOnDrop: Boolean,
    ): Found<E> =
        // real time even inside runTest, whose virtual clock would turn the polling into a busy loop
        withContext(Dispatchers.Default) {
            val start = TimeSource.Monotonic.markNow()
            var cursor = query.afterSeq
            var note = ""
            val events = mutableListOf<E>()
            var found: Found<E>
            do {
                val sentAt = start.elapsedNow()
                found = within(timeout - sentAt) { queryEvents(query, cursor, count - events.size) }
                events += found.events
                // a later query starts past the drop and no longer reports it
                note = note.ifEmpty { found.note }
                val done = events.size >= count || (stopOnDrop && note.isNotEmpty()) || sentAt >= timeout
                if (!done) {
                    // only what arrives from now on: the earlier events are already collected or do not meet the query
                    cursor = maxOf(found.lastSeq, cursor)
                    pause(timeout - start.elapsedNow())
                }
            } while (!done)
            Found(events, found.lastSeq, note)
        }

    /**
     * Runs one request of a wait, giving it what is left of the wait plus a second to get the last answer;
     * a server that does not answer in time fails the check.
     */
    internal suspend fun <T : Any> within(
        remaining: Duration,
        request: suspend () -> T,
    ): T =
        withTimeoutOrNull(maxOf(remaining + 1.seconds, 1.milliseconds)) { withContext(Waiting) { request() } }
            ?: throw AssertionError("The server did not answer in time")

    /** Runs a lookup that only explains a failure; `null` if it fails or stalls, so that it cannot replace that failure. */
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    internal suspend fun <T : Any> explain(lookup: suspend () -> T): T? =
        withTimeoutOrNull(1.seconds) {
            try {
                lookup()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }

    /** Pauses between two requests of a wait, never past its end. */
    internal suspend fun pause(remaining: Duration): Unit = delay(remaining.coerceIn(Duration.ZERO, 20.milliseconds))

    private suspend fun latestEvents(): String {
        val events =
            explain { events(EventQuery.any()) } ?: return "the events could not be listed"
        val latest = events.takeLast(LATEST_EVENTS_SHOWN)
        return if (latest.isEmpty()) "no events were recorded" else "the latest events:${lines(latest)}"
    }

    private fun lines(events: List<Event>): String = events.joinToString("") { "\n  $it" }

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

    /** Clears all stubs and the journal, for every client of this server; on a [Mokksy.scope], only its own. */
    public suspend fun reset() {
        val response = send(HttpMethod.Post, "/__mokksy/reset")
        check(response.status.isSuccess()) { "Reset failed: ${response.status.value} ${response.bodyAsText()}" }
    }

    /**
     * Received requests the journal still holds, oldest first; on a [Mokksy.scope], only its own.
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
     * if the journal dropped unmatched requests to keep within its limits. Unmatched WebSocket messages are not
     * counted: use [verifyNoUnexpectedMessages].
     */
    public suspend fun verifyNoUnexpectedRequests(): Unit = verifyNoUnmatched { true }

    /**
     * Fails with the WebSocket messages no stub matched, each with its text and the conditions its closest stub
     * failed, if there are any; also fails if the journal dropped unmatched messages to keep within its limits.
     *
     * ```kotlin
     * mokksy.verifyNoUnexpectedMessages()
     * ```
     */
    public suspend fun verifyNoUnexpectedMessages() {
        val (response, body) = journalResponse("/__mokksy/unmatched/messages")
        val unmatched = RecordedRequest.parse(body)
        val note = droppedNote(response, "messages")
        if (note.isNotEmpty() || unmatched.isNotEmpty()) {
            throw AssertionError("Unexpected messages:\n" + RecordedRequest.describeMisses(unmatched) + note)
        }
    }

    private fun droppedNote(
        response: HttpResponse,
        what: String,
    ): String =
        response.headers["mokksy-journal-dropped-unmatched"]
            ?.let { "\n$it unmatched $what were dropped from the journal" }
            .orEmpty()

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
        return RecordedRequest.parse(body) to droppedNote(response, "requests")
    }

    /** Fails if a registered stub has not matched any request since the journal was last cleared. */
    public suspend fun verifyNoUnmatchedStubs() {
        val response = send(HttpMethod.Get, "/__mokksy/stubs")
        val stubs = response.bodyAsText()
        check(response.status == HttpStatusCode.OK) { "Cannot list stubs: ${response.status.value} $stubs" }
        val unmatched =
            Json.parseToJsonElement(stubs).jsonArray.map { it.jsonObject }.filter {
                it.getValue("matchCount").jsonPrimitive.long == 0L
            }
        if (unmatched.isEmpty()) return
        val lines =
            unmatched.joinToString("") { stub ->
                fun text(key: String) = (stub[key] as? JsonPrimitive)?.contentOrNull
                val name = text("name")?.let { " ($it)" }.orEmpty()
                "\n  " + "${text("id")}$name ${text("method").orEmpty()} ${text("path").orEmpty()}".trimEnd()
            }
        throw AssertionError("Stubs that matched no request:$lines")
    }

    internal suspend fun countRequestsOf(stubId: String): Int =
        checkNotNull(requestsResponse(stubId).headers["x-mokksy-count"]) { "no x-mokksy-count header" }.toInt()

    internal suspend fun requestsOf(stubId: String): List<RecordedRequest> =
        RecordedRequest.parse(requestsResponse(stubId).bodyAsText())

    private suspend fun journal(path: String): List<RecordedRequest> =
        RecordedRequest.parse(journalResponse(path).second)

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

    private suspend fun send(
        method: HttpMethod,
        path: String,
        body: String? = null,
    ): HttpResponse {
        val waiting = currentCoroutineContext()[WaitingKey] != null
        return http.request(url + path) {
            this.method = method
            // a wait bounds its requests itself, and may be longer than the client's own timeout
            if (waiting) {
                timeout { requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS }
            }
            scope?.let { parameter("scope", it) }
            if (body != null) setBody(TextContent(body, ContentType.Application.Json))
        }
    }
}

/**
 * The whole server.
 *
 * ```kotlin
 * Mokksy.connect("http://127.0.0.1:4242").use { mokksy ->
 *     mokksy.withScope { scope -> scope.openai.chat() replyText "Hello" }
 * }
 * ```
 */
public class Mokksy private constructor(
    url: String,
    private val onClose: () -> Unit,
    http: HttpClient,
    private val ownsHttp: Boolean,
) : MokksyClient(url, null, http) {
    private var closed = false

    internal constructor(url: String, onClose: () -> Unit = {}) : this(
        url,
        onClose,
        HttpClient { install(HttpTimeout) { requestTimeoutMillis = ADMIN_TIMEOUT_MS } },
        ownsHttp = true,
    )

    /** The whole server through the same client; [close] leaves both running. */
    internal fun sharedView(): Mokksy = Mokksy(url, {}, http, ownsHttp = false)

    /**
     * A private view of this server: its stubs answer only requests sent to its [baseUrl], and its request log,
     * verifications and [reset] cover only those. Stubs registered on the whole server still answer in every
     * scope, after the scope's own. [close] removes what the scope holds; in suspending code prefer [withScope].
     */
    public fun scope(): MokksyScope = MokksyScope(url, Random.nextLong().toULong().toString(SCOPE_ID_RADIX), http)

    /**
     * Runs [block] with a new [Mokksy.scope] and removes the scope's stubs and requests afterwards. A stub builder of the
     * scope that was neither extended nor answered then fails a successful block with [IllegalStateException]; after
     * a failed block it is only logged.
     *
     * ```kotlin
     * mokksy.withScope { scope ->
     *     scope.openai.chat() replyText "Hello"
     *     // point the OpenAI SDK at "${scope.baseUrl()}/v1"
     *     scope.verifyNoUnexpectedRequests()
     * }
     * ```
     */
    public suspend fun <T> withScope(block: suspend (MokksyScope) -> T): T {
        val child = scope()
        val result =
            try {
                block(child)
            } catch (
                @Suppress("TooGenericExceptionCaught") failure: Throwable, // rethrown with any cleanup failure
            ) {
                try {
                    withContext(NonCancellable) { child.finish(failOnUnfinished = false) }
                } catch (
                    @Suppress("TooGenericExceptionCaught") cleanup: Throwable,
                ) {
                    failure.addSuppressed(cleanup)
                }
                throw failure
            }
        withContext(NonCancellable) { child.finish(failOnUnfinished = true) }
        return result
    }

    /** Releases the client, and stops the server if this client started it. */
    override fun close() {
        if (closed) return
        closed = true
        if (ownsHttp) http.close()
        onClose()
    }

    public companion object {
        /** Connects to a server that is already running. [close] leaves it running. */
        public suspend fun connect(baseUrl: String): Mokksy {
            // a relative URL would resolve against localhost and could hit an unrelated service
            val scheme = baseUrl.substringBefore("://", "").lowercase()
            val host = baseUrl.substringAfter("://", "").substringBefore('/').substringBefore(':')
            require(scheme in setOf("http", "https") && host.isNotBlank() && ' ' !in host) {
                "Not an absolute http(s) URL: '$baseUrl'"
            }
            val server = Mokksy(baseUrl.trimEnd('/'))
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

/**
 * A private view of a server, from [Mokksy.scope]: its stubs, journal and [reset] are its own.
 */
public class MokksyScope internal constructor(
    url: String,
    id: String,
    http: HttpClient,
) : MokksyClient(url, id, http) {
    /** The builders neither extended nor answered, each with where it was created. */
    private val unfinished = MutableStateFlow(emptyMap<Stub<*, *>, Throwable>())
    private var closed = false

    override fun track(stub: Stub<*, *>) {
        val created = Throwable("Stub builder created here")
        unfinished.update { it + (stub to created) }
    }

    override fun untrack(stub: Stub<*, *>) {
        unfinished.update { it - stub }
    }

    /**
     * Removes the scope's stubs and requests, blocking until done.
     *
     * @throws IllegalStateException naming every builder that was neither extended nor answered
     */
    override fun close() {
        runBlocking { finish(failOnUnfinished = true) }
    }

    internal suspend fun finish(failOnUnfinished: Boolean) {
        if (closed) return
        reset()
        closed = true
        val sites = unfinished.value.values.map(::callSite)
        if (sites.isEmpty()) return
        val failure =
            "Unfinished stub: a builder was neither extended nor answered, created" +
                sites.joinToString("") { "\n  $it" }
        check(!failOnUnfinished) { failure }
        println(failure)
    }
}

/** Where [created] was thrown outside this library. */
internal expect fun callSite(created: Throwable): String
