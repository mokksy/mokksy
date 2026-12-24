package dev.mokksy.docs.mokksy.clients;

import dev.mokksy.client.MokksyServer;
import dev.mokksy.client.StreamScript;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ClientsTest {
// snips-start: clients_scope_java
private final MokksyServer mokksy = MokksyServer.shared().scope();

@AfterEach
void afterEach() {
    try {
        mokksy.verifyNoUnexpectedRequests();
    } finally {
        mokksy.reset();
    }
}
// snips-end: clients_scope_java

    @Test
    void firstTestRuns() throws Exception {
        // [CLIENT-40]
        FirstTest.main(new String[0]);
    }

    @Test
    void registersErrorRawAndStreamStubs() {
        // [CLIENT-22, CLIENT-60]
// snips-start: clients_errors_java
mokksy.openai().chat().userMessageContains("boom").replyError(429,
    "{\"error\":{\"message\":\"Rate limit reached\",\"type\":\"rate_limit_error\"}}",
    "application/json");
// snips-end: clients_errors_java

// snips-start: clients_raw_java
mokksy.register("{\"method\":\"GET\",\"path\":\"/ping\",\"respond\":{\"kind\":\"raw\",\"body\":\"pong\"}}");
// snips-end: clients_raw_java

// snips-start: clients_stream_java
mokksy.stream("/events").replyScript(
    new StreamScript()
        .chunk("hello")
        .error("upstream failed", Duration.ofMillis(200))
        .abort(Duration.ofMillis(50)));
// snips-end: clients_stream_java
    }

    /** Compiled only: {@code awaitLiveStream} needs a client that is reading the stream. */
    void liveStream() {
// snips-start: clients_live_java
mokksy.stream("/live").replyLive();
// your client sends POST /live and starts reading, then:
var live = mokksy.awaitLiveStream("/live", Duration.ofSeconds(5));
live.chunk("hello");
live.close();
// snips-end: clients_live_java
    }

    /** Compiled only: needs a server already listening on the documented port. */
    void connectToRemoteServer() throws Exception {
// snips-start: clients_remote_java
var mokksy = MokksyServer.connect("http://127.0.0.1:4242");
// snips-end: clients_remote_java
    }
}
