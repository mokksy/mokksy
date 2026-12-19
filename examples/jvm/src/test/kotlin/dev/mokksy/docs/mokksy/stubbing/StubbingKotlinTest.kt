package dev.mokksy.docs.mokksy.stubbing

import dev.mokksy.kotlin.client.HttpStub
import dev.mokksy.docs.mokksy.sharedMokksy
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

class StubbingKotlinTest {
    private val mokksy = sharedMokksy.scope()
    private val client = HttpClient()

    @AfterEach
    fun afterEach() {
        client.close()
        mokksy.close()
    }

    @Test
    fun `get`() {
        // [SRV-42, SRV-73]
        runBlocking {
// snips-start: stubbing_get
// given
val expectedResponse = """{"response": "Pong"}"""

mokksy.stub(HttpStub.Method.GET, "/ping")
    .header("Foo", "bar")
    .reply(expectedResponse, contentType = "application/json")

// when
val result = client.get("${mokksy.baseUrl()}/ping") {
    headers.append("Foo", "bar")
}

// then
result.status shouldBe HttpStatusCode.OK
result.bodyAsText() shouldBe expectedResponse
// snips-end: stubbing_get
        }
    }

    @Test
    fun `not_found`() {
        // [SRV-63]
        runBlocking {
mokksy.stub(HttpStub.Method.GET, "/ping").header("Foo", "bar").reply("Pong")
// snips-start: stubbing_not_found
val notFound = client.get("${mokksy.baseUrl()}/ping") {
    headers.append("Foo", "baz")
}

notFound.status shouldBe HttpStatusCode.NotFound
// snips-end: stubbing_not_found
        }
    }

    @Test
    fun `post`() {
        // [SRV-46, SRV-72]
        runBlocking {
// snips-start: stubbing_post
// given
val expectedBody = """{"id":"42","name":"thing-42"}"""

mokksy.stub(HttpStub.Method.POST, "/things")
    .bodyContains("\"42\"")
    .reply(
        expectedBody,
        status = HttpStub.BodyStatus(201),
        contentType = "application/json",
        headers = mapOf("Location" to "/things/42", "Foo" to "bar"),
    )

// when
val result = client.post("${mokksy.baseUrl()}/things") {
    contentType(ContentType.Application.Json)
    setBody("""{"id":"42"}""")
}

// then
result.status shouldBe HttpStatusCode.Created
result.bodyAsText() shouldBe expectedBody
result.headers["Location"] shouldBe "/things/42"
result.headers["Foo"] shouldBe "bar"
// snips-end: stubbing_post
        }
    }

    @Test
    fun `body`() {
        // [SRV-47, SRV-49]
        runBlocking {
// snips-start: stubbing_body
mokksy.stub(HttpStub.Method.POST, "/items")
    .matchEquals("/name", "\"widget\"")
    .matchEquals("/quantity", "3")
    .reply("accepted", status = HttpStub.BodyStatus(201))

val result = client.post("${mokksy.baseUrl()}/items") {
    contentType(ContentType.Application.Json)
    setBody("""{"name":"widget","quantity":3}""")
}

result.status shouldBe HttpStatusCode.Created
result.bodyAsText() shouldBe "accepted"
// snips-end: stubbing_body
        }
    }

    @Test
    fun `status`() {
        // [SRV-73]
        runBlocking {
// snips-start: stubbing_status
mokksy.stub(HttpStub.Method.DELETE, "/accounts/42").reply(status = 204)

val response = client.delete("${mokksy.baseUrl()}/accounts/42")

response.status shouldBe HttpStatusCode.NoContent
// snips-end: stubbing_status
        }
    }

    @Test
    fun `once`() {
        // [SRV-61]
        runBlocking {
// snips-start: stubbing_once
mokksy.stub(HttpStub.Method.GET, "/token").once().reply("test-token")

client.get("${mokksy.baseUrl()}/token").status shouldBe HttpStatusCode.OK
client.get("${mokksy.baseUrl()}/token").status shouldBe HttpStatusCode.NotFound
// snips-end: stubbing_once
        }
    }
}
