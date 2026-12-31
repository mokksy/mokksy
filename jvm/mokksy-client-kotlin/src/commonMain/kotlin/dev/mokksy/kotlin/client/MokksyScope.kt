package dev.mokksy.kotlin.client

import io.ktor.client.HttpClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking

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
