package dev.mokksy.docs.mokksy.verification;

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

class VerificationLifecycleTest {
// snips-start: verification_lifecycle
private final MokksyServer mokksy = MokksyServer.shared().scope();

@AfterEach
void afterEach() {
    try {
        mokksy.verifyNoUnexpectedRequests();
        mokksy.verifyNoUnmatchedStubs();
    } finally {
        mokksy.reset();
    }
}
// snips-end: verification_lifecycle

    @Test
    void verifiesMatchedRequestsAfterTest() throws Exception {
        // [CLIENT-40, CLIENT-41]
        mokksy.stub(HttpStub.Method.GET, "/ping").reply("pong");
        var response = HttpClient.newHttpClient().send(
            HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + "/ping")).build(),
            HttpResponse.BodyHandlers.ofString());
        assertThat(response.body()).isEqualTo("pong");
    }

    @Test
    void resetsScopeEvenWhenVerificationFails() {
        // [CLIENT-41, SRV-94]
        mokksy.stub(HttpStub.Method.GET, "/unused").reply("unused");
        assertThatThrownBy(this::afterEach).isInstanceOf(AssertionError.class);
        mokksy.verifyNoUnmatchedStubs();
    }
}
