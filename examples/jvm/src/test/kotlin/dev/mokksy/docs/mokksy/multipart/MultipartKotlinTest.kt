package dev.mokksy.docs.mokksy.multipart

import dev.mokksy.kotlin.client.HttpStub
import dev.mokksy.docs.mokksy.sharedMokksy
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test

class MultipartKotlinTest {
    private val mokksy = sharedMokksy.scope()
    private val client = HttpClient()

    @AfterEach
    fun afterEach() {
        client.close()
        mokksy.close()
    }

    @Test
    fun `upload`() {
        // [SRV-52]
        runBlocking {
// snips-start: multipart_upload
mokksy.stub(HttpStub.Method.POST, "/upload")
    .matchEquals("/description", "\"Mokksy upload\"")
    .matchEquals("/avatar/filename", "\"photo.bin\"")
    .matchEquals("/avatar/contentType", "\"application/octet-stream\"")
    .matchEquals("/avatar/text", "\"expected\"")
    .reply("file-upload-ok")
// snips-end: multipart_upload

client.post("${mokksy.baseUrl()}/upload") {
    setBody(TextContent("--b\r\nContent-Disposition: form-data; name=\"description\"\r\n\r\nMokksy upload\r\n--b\r\nContent-Disposition: form-data; name=\"avatar\"; filename=\"photo.bin\"\r\nContent-Type: application/octet-stream\r\n\r\nexpected\r\n--b--\r\n", ContentType.parse("multipart/form-data; boundary=b")))
}.bodyAsText() shouldBe "file-upload-ok"
        }
    }

    @Test
    fun `encoding`() {
        // [SRV-52, SRV-138]
        runBlocking {
// snips-start: multipart_encoding
mokksy.stub(HttpStub.Method.POST, "/multipart-only")
    .matchContains("header:content-type", "multipart/form-data")
    .matchEquals("/key", "\"value\"")
    .reply("multipart-only-ok")
// snips-end: multipart_encoding

client.post("${mokksy.baseUrl()}/multipart-only") {
    setBody(TextContent("--b\r\nContent-Disposition: form-data; name=\"key\"\r\n\r\nvalue\r\n--b--\r\n", ContentType.parse("multipart/form-data; boundary=b")))
}.bodyAsText() shouldBe "multipart-only-ok"
        }
    }

    @Test
    fun `mixed`() {
        // [SRV-52, SRV-138]
        runBlocking {
// snips-start: multipart_mixed
mokksy.stub(HttpStub.Method.POST, "/multipart-mixed")
    .matchContains("header:content-type", "multipart/mixed")
    .matchEquals("/metadata/contentType", "\"application/json\"")
    .matchContains("/metadata/text", "Ktor logo")
    .matchEquals("/image/contentType", "\"image/png\"")
    .reply("multipart-mixed-ok")
// snips-end: multipart_mixed

client.post("${mokksy.baseUrl()}/multipart-mixed") {
    setBody(TextContent("--b\r\nContent-Disposition: form-data; name=\"metadata\"\r\nContent-Type: application/json\r\n\r\n{\"title\":\"Ktor logo\"}\r\n--b\r\nContent-Disposition: form-data; name=\"image\"\r\nContent-Type: image/png\r\n\r\npng-bytes\r\n--b--\r\n", ContentType.parse("multipart/mixed; boundary=b")))
}.bodyAsText() shouldBe "multipart-mixed-ok"
        }
    }
}
