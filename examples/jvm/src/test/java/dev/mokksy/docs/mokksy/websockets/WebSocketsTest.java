package dev.mokksy.docs.mokksy.websockets;

import static org.assertj.core.api.Assertions.assertThat;

import dev.mokksy.client.Mokksy;
import dev.mokksy.client.MokksyScope;
import dev.mokksy.client.StreamScript;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class WebSocketsTest {
    private final MokksyScope mokksy = Mokksy.shared().scope();
    private final HttpClient httpClient = HttpClient.newHttpClient();

    @AfterEach
    void afterEach() {
        mokksy.reset();
    }

    /** Stands in for the code under test: a WebSocket client that hands out what it receives, one by one. */
    private final class Socket implements WebSocket.Listener {
        private final LinkedBlockingQueue<String> frames = new LinkedBlockingQueue<>();
        private final WebSocket socket;

        Socket(String path) {
            var uri = URI.create(mokksy.baseUrl().replaceFirst("^http", "ws") + path);
            socket = httpClient.newWebSocketBuilder().buildAsync(uri, this).join();
        }

        @Override
        public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
            // the messages of this example fit into one part
            frames.add(data.toString());
            ws.request(1);
            return null;
        }

        String next() throws InterruptedException {
            return frames.poll(5, TimeUnit.SECONDS);
        }

        void send(String text) {
            socket.sendText(text, true).join();
        }
    }

    @Test
    void reply() throws Exception {
        // [CLIENT-84, CLIENT-87]
// snips-start: websockets_reply
mokksy.webSocket("/chat")
    .onOpen().reply(new StreamScript().send("{\"type\":\"ready\"}"));
var pings = mokksy.webSocket("/chat").onMessage()
    .body("/type", "ping")
    .reply(new StreamScript().send("{\"type\":\"pong\"}"));

var socket = new Socket("/chat"); // your code
assertThat(socket.next()).isEqualTo("{\"type\":\"ready\"}");
socket.send("{\"type\":\"ping\"}");
assertThat(socket.next()).isEqualTo("{\"type\":\"pong\"}");

pings.verify(1);
mokksy.verifyNoUnexpectedMessages();
// snips-end: websockets_reply
    }

    @Test
    void drive() throws Exception {
        // [CLIENT-85]
// snips-start: websockets_drive
var feed = mokksy.webSocket("/feed").onOpen().reply(new StreamScript());
var socket = new Socket("/feed"); // your code
socket.send("{\"type\":\"subscribe\",\"topic\":\"prices\"}");

var connection = feed.awaitConnection(Duration.ofSeconds(5));
var subscribe = connection.awaitMessage();
assertThat(subscribe.body("/topic")).isEqualTo("prices");

connection.send("{\"price\":42}");
assertThat(socket.next()).isEqualTo("{\"price\":42}"); // your code received it

connection.close(1001, "going away");
// snips-end: websockets_drive
    }
}
