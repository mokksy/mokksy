package dev.mokksy.kotlin.client

import io.ktor.http.HttpStatusCode
import kotlin.jvm.JvmInline

private const val LAST_FINAL_STATUS = 599
private val finalStatusCodes = HttpStatusCode.OK.value..LAST_FINAL_STATUS
private val contentlessCodes =
    setOf(HttpStatusCode.NoContent.value, HttpStatusCode.ResetContent.value, HttpStatusCode.NotModified.value)

/** An HTTP endpoint, for example `server.stub(HttpStub.Method.GET, "/health").reply("ok")`. */
public class HttpStub internal constructor(server: MokksyServer, method: Method, path: String) :
    Stub<HttpStub>(server, path, method.name) {
    override fun newInstance(): Stub<HttpStub> = HttpStub(server, Method.valueOf(method), path)

    /** HTTP methods supported by the fluent builder. */
    public enum class Method { GET, POST, PUT, PATCH, DELETE, HEAD, OPTIONS }

    /** A final HTTP status that permits response content. */
    @JvmInline
    public value class BodyStatus(public val code: Int) {
        init {
            require(code in finalStatusCodes && code !in contentlessCodes) {
                "Status does not permit a response body: $code"
            }
        }
    }

    /** Registers a status-only response, for example `reply(status = 204)`. */
    public suspend fun reply(status: Int): RegisteredStub {
        require(status in finalStatusCodes) { "Expected a final HTTP status" }
        return raw(status, "", "text/plain", emptyMap())
    }

    /** Registers the response and returns its handle. */
    public suspend fun reply(
        body: String,
        status: BodyStatus = BodyStatus(HttpStatusCode.OK.value),
        contentType: String = "text/plain",
        headers: Map<String, String> = emptyMap(),
    ): RegisteredStub = raw(status.code, body, contentType, headers)
}
