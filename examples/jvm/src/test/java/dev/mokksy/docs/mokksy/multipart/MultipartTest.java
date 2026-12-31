package dev.mokksy.docs.mokksy.multipart;

import dev.mokksy.client.Match;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mokksy.client.HttpStub;
import dev.mokksy.client.Mokksy;
import dev.mokksy.client.MokksyScope;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class MultipartTest {
    private final MokksyScope mokksy = Mokksy.shared().scope();
    private final HttpClient httpClient = HttpClient.newHttpClient();

    @AfterEach
    void afterEach() {
        mokksy.reset();
    }

    @Test
    void upload() throws Exception {
        // [SRV-52]
// snips-start: multipart_upload
mokksy.post("/upload")
    .body("/description", "Mokksy upload")
    .body("/avatar/filename", "photo.bin")
    .body("/avatar/contentType", "application/octet-stream")
    .body("/avatar/text", "expected")
    .replyText("file-upload-ok");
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
mokksy.post("/multipart-only")
    .body("header:content-type", Match.contains("multipart/form-data"))
    .body("/key", "value")
    .replyText("multipart-only-ok");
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
mokksy.post("/multipart-mixed")
    .body("header:content-type", Match.contains("multipart/mixed"))
    .body("/metadata/contentType", "application/json")
    .body("/metadata/text", Match.contains("Ktor logo"))
    .body("/image/contentType", "image/png")
    .replyText("multipart-mixed-ok");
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
