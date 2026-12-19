package dev.mokksy.docs.mokksy.multipart;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mokksy.client.HttpStub;
import dev.mokksy.client.MokksyServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class MultipartTest {
    private final MokksyServer mokksy = MokksyServer.shared().scope();
    private final HttpClient httpClient = HttpClient.newHttpClient();

    @AfterEach
    void afterEach() {
        mokksy.reset();
    }

    @Test
    void upload() throws Exception {
        // [SRV-52]
// snips-start: multipart_upload
mokksy.stub(HttpStub.Method.POST, "/upload")
    .matchEquals("/description", "\"Mokksy upload\"")
    .matchEquals("/avatar/filename", "\"photo.bin\"")
    .matchEquals("/avatar/contentType", "\"application/octet-stream\"")
    .matchEquals("/avatar/text", "\"expected\"")
    .reply("file-upload-ok");
// snips-end: multipart_upload

var response = httpClient.send(
    HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/upload"))
        .header("Content-Type", "multipart/form-data; boundary=b")
        .POST(HttpRequest.BodyPublishers.ofString("--b\r\nContent-Disposition: form-data; name=\"description\"\r\n\r\nMokksy upload\r\n--b\r\nContent-Disposition: form-data; name=\"avatar\"; filename=\"photo.bin\"\r\nContent-Type: application/octet-stream\r\n\r\nexpected\r\n--b--\r\n"))
        .build(),
    HttpResponse.BodyHandlers.ofString());
assertThat(response.body()).isEqualTo("file-upload-ok");
    }

    @Test
    void encoding() throws Exception {
        // [SRV-52, SRV-138]
// snips-start: multipart_encoding
mokksy.stub(HttpStub.Method.POST, "/multipart-only")
    .matchContains("header:content-type", "multipart/form-data")
    .matchEquals("/key", "\"value\"")
    .reply("multipart-only-ok");
// snips-end: multipart_encoding

var response = httpClient.send(
    HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/multipart-only"))
        .header("Content-Type", "multipart/form-data; boundary=b")
        .POST(HttpRequest.BodyPublishers.ofString("--b\r\nContent-Disposition: form-data; name=\"key\"\r\n\r\nvalue\r\n--b--\r\n"))
        .build(),
    HttpResponse.BodyHandlers.ofString());
assertThat(response.body()).isEqualTo("multipart-only-ok");
    }

    @Test
    void mixed() throws Exception {
        // [SRV-52, SRV-138]
// snips-start: multipart_mixed
mokksy.stub(HttpStub.Method.POST, "/multipart-mixed")
    .matchContains("header:content-type", "multipart/mixed")
    .matchEquals("/metadata/contentType", "\"application/json\"")
    .matchContains("/metadata/text", "Ktor logo")
    .matchEquals("/image/contentType", "\"image/png\"")
    .reply("multipart-mixed-ok");
// snips-end: multipart_mixed

var response = httpClient.send(
    HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/multipart-mixed"))
        .header("Content-Type", "multipart/mixed; boundary=b")
        .POST(HttpRequest.BodyPublishers.ofString("--b\r\nContent-Disposition: form-data; name=\"metadata\"\r\nContent-Type: application/json\r\n\r\n{\"title\":\"Ktor logo\"}\r\n--b\r\nContent-Disposition: form-data; name=\"image\"\r\nContent-Type: image/png\r\n\r\npng-bytes\r\n--b--\r\n"))
        .build(),
    HttpResponse.BodyHandlers.ofString());
assertThat(response.body()).isEqualTo("multipart-mixed-ok");
    }
}
