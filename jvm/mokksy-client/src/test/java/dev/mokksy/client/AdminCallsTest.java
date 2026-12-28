package dev.mokksy.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class AdminCallsTest {
  /** Looks healthy and holds one live stream, but refuses every other admin call. */
  private static HttpServer refusingServer() throws IOException {
    var http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    http.createContext("/", exchange -> {
      var path = exchange.getRequestURI().getPath();
      var status = path.equals("/__mokksy/health") || path.equals("/__mokksy/streams") ? 200 : 500;
      var body = (path.equals("/__mokksy/streams") ? "[{\"id\":\"s1\"}]" : "refused").getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(status, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
    http.start();
    return http;
  }

  private static HttpResponse<String> send(String url, String path) throws Exception {
    var request = HttpRequest.newBuilder(URI.create(url + path)).POST(HttpRequest.BodyPublishers.ofString("{}")).build();
    return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void resetRemovesStubsAndRequests() throws Exception {
    // [CLIENT-42, CLIENT-35]
    // own server: reset covers every client of it
    try (var server = MokksyServer.start()) {
      server.register("{\"path\":\"/ping\",\"respond\":{\"kind\":\"raw\",\"body\":\"hi\"}}");
      assertThat(send(server.baseUrl(), "/ping").body()).isEqualTo("hi");
      assertThat(server.requests()).isNotEmpty();

      server.reset();

      assertThat(server.requests()).isEmpty();
      assertThat(send(server.baseUrl(), "/ping").statusCode()).isEqualTo(404);
    }
  }

  @Test
  void resetFailsWhenTheServerRefuses() throws Exception {
    // [CLIENT-42]
    var http = refusingServer();
    try (var client = MokksyServer.connect("http://127.0.0.1:" + http.getAddress().getPort())) {
      assertThatThrownBy(client::reset).isInstanceOf(IllegalStateException.class).hasMessageContaining("500");
    } finally {
      http.stop(0);
    }
  }

  @Test
  void liveStreamCommandsFailWhenTheServerRejectsThem() throws Exception {
    // [CLIENT-63]
    var http = refusingServer();
    try (var client = MokksyServer.connect("http://127.0.0.1:" + http.getAddress().getPort())) {
      var live = client.awaitLiveStream("/events", Duration.ofSeconds(5));

      assertThatThrownBy(() -> live.chunk("x")).isInstanceOf(IllegalStateException.class);
      assertThatThrownBy(() -> live.error("x")).isInstanceOf(IllegalStateException.class);
      assertThatThrownBy(live::close).isInstanceOf(IllegalStateException.class);
      assertThatThrownBy(live::abort).isInstanceOf(IllegalStateException.class);
    } finally {
      http.stop(0);
    }
  }

  @Test
  void unexpectedRequestsCheckFailsWhenTheServerDroppedUnmatchedEntries() throws Exception {
    // [CLIENT-73, CLIENT-34]
    var http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    http.createContext("/", exchange -> {
      var adding = exchange.getRequestMethod().equals("POST");
      var body = (adding ? "{\"id\":\"s\"}" : "[]").getBytes(StandardCharsets.UTF_8);
      exchange.getResponseHeaders().add("x-mokksy-count", "0");
      exchange.getResponseHeaders().add("Mokksy-Journal-Dropped-Unmatched", "3");
      exchange.sendResponseHeaders(adding ? 201 : 200, body.length);
      exchange.getResponseBody().write(body);
      exchange.close();
    });
    http.start();
    try (var client = MokksyServer.connect("http://127.0.0.1:" + http.getAddress().getPort())) {
      assertThatThrownBy(client::verifyNoUnexpectedRequests)
          .isInstanceOf(AssertionError.class)
          .hasMessageContaining("3 unmatched requests were dropped");
      var stub = client.register("{\"path\":\"/p\",\"respond\":{\"kind\":\"raw\"}}");
      assertThatThrownBy(() -> stub.verify(1))
          .isInstanceOf(AssertionError.class)
          .hasMessageContaining("3 unmatched requests were dropped");
    } finally {
      http.stop(0);
    }
  }
}
