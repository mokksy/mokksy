package dev.mokksy.docs.mokksy.ktorintegration

// snips-start: ktor_app
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing

/**
 * The application under test: the address of the upstream API is a parameter, so a test can replace it.
 * The application closes the client it creates; a client passed as [http] stays the caller's to close.
 */
fun Application.riskModule(riskApiUrl: String, http: HttpClient? = null) {
    val client = http ?: HttpClient().also { owned -> monitor.subscribe(ApplicationStopped) { owned.close() } }
    routing {
        get("/customers/{id}/risk") {
            val upstream = client.get("$riskApiUrl/risk/${call.parameters["id"]}")
            if (upstream.status.isSuccess()) {
                call.respondText(upstream.bodyAsText(), ContentType.Application.Json)
            } else {
                call.respondText("risk service unavailable", status = HttpStatusCode.BadGateway)
            }
        }
    }
}
// snips-end: ktor_app
