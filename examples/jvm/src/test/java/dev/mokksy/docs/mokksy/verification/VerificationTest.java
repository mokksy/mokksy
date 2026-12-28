package dev.mokksy.docs.mokksy.verification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mokksy.client.EventQuery;
import dev.mokksy.client.HttpStub;
import dev.mokksy.client.MokksyServer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class VerificationTest {
    private final MokksyServer mokksy = MokksyServer.shared().scope();
    private final HttpClient httpClient = HttpClient.newHttpClient();

    @AfterEach
    void afterEach() {
        mokksy.reset();
    }

    @Test
    void unmatched_stubs() throws Exception {
        // [CLIENT-41]
mokksy.stub(HttpStub.Method.GET, "/used").reply("ok");
httpClient.send(HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/used")).build(), HttpResponse.BodyHandlers.ofString());
// snips-start: verification_unmatched_stubs
// Fails if any stub has never been matched
mokksy.verifyNoUnmatchedStubs();
// snips-end: verification_unmatched_stubs
    }

    @Test
    void unexpected_requests() throws Exception {
        // [CLIENT-40]
// snips-start: verification_unexpected_requests
// Fails if any request arrived with no matching stub
mokksy.verifyNoUnexpectedRequests();
// snips-end: verification_unexpected_requests
    }

    @Test
    void inspect() throws Exception {
        // [CLIENT-31, CLIENT-34, CLIENT-35]
// snips-start: verification_inspect
var stub = mokksy.stub(HttpStub.Method.GET, "/accounts/42").reply("found");

httpClient.send(
    HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/accounts/42")).build(),
    HttpResponse.BodyHandlers.ofString());
httpClient.send(
    HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/unknown")).build(),
    HttpResponse.BodyHandlers.ofString());

stub.verify(1);                                               // served exactly one request
assertThat(stub.requests().get(0).path()).isEqualTo("/accounts/42");
assertThat(mokksy.unmatchedRequests().get(0).path()).isEqualTo("/unknown"); // matched no stub
// snips-end: verification_inspect
    }

    @Test
    void reset() throws Exception {
        // [SRV-94]
// snips-start: verification_reset
// Clears the stubs and the journal of this client's scope
mokksy.reset();
// snips-end: verification_reset
    }

    @Test
    void events() throws Exception {
        // [CLIENT-80, CLIENT-81]
mokksy.stub(HttpStub.Method.POST, "/authorize").reply("ok");
mokksy.stub(HttpStub.Method.POST, "/capture").reply("ok");
for (var path : new String[] {"/authorize", "/capture"}) {
    httpClient.send(
        HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + path)).POST(HttpRequest.BodyPublishers.ofString("{}")).build(),
        HttpResponse.BodyHandlers.ofString());
}
// snips-start: verification_events
// Waits up to 5 seconds for the request
var captured = mokksy.awaitEvent(EventQuery.request("/capture"));
assertThat(captured.request().method()).isEqualTo("POST");

mokksy.verifyOrder(EventQuery.request("/authorize"), EventQuery.request("/capture"));
mokksy.verifyNoEvents(EventQuery.request("/refund"), Duration.ofMillis(100));
// snips-end: verification_events
    }
}
