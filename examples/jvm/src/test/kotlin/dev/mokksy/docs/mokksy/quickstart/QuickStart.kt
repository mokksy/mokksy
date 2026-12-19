package dev.mokksy.docs.mokksy.quickstart

// snips-start: quickstart_kotlin
import dev.mokksy.kotlin.client.HttpStub
import dev.mokksy.kotlin.client.MokksyServer
import dev.mokksy.kotlin.client.start
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

suspend fun main() {
    val body = """{"id":"42","status":"active"}"""
    MokksyServer.start().use { mokksy ->
        mokksy.stub(HttpStub.Method.GET, "/accounts/42")
            .reply(body, contentType = "application/json")

        val request = HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/accounts/42"))
            .GET().build()
        val response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() == 200)
        check(response.body() == body)
    }
}
// snips-end: quickstart_kotlin
