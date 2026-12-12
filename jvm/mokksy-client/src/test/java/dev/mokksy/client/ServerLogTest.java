package dev.mokksy.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;

@Isolated // replaces System.err
class ServerLogTest {
  @Test
  void receivedRequestsAreLoggedToSystemErr() throws Exception {
    // [JAVA-13, SRV-120, SRV-121]
    var original = System.err;
    var captured = new ByteArrayOutputStream();
    System.setErr(new PrintStream(captured, true));
    try (var server = MokksyServer.start()) {
      var request = HttpRequest.newBuilder(URI.create(server.baseUrl() + "/logged?key=secret"))
          .header("X-Token", "hdr-secret")
          .POST(HttpRequest.BodyPublishers.ofString("the body"))
          .build();
      HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding());

      // the log arrives on another thread
      var deadline = System.nanoTime() + 5_000_000_000L;
      while (!captured.toString().contains("the body") && System.nanoTime() < deadline) {
        Thread.sleep(20);
      }
    } finally {
      System.setErr(original);
    }

    assertThat(captured.toString().replaceAll("\u001B\\[[0-9;]*m", ""))
        .contains("mokksy: POST /logged -> 404 no matching stub")
        .contains("the body")
        .doesNotContain("secret")
        .doesNotContain("hdr-secret");
  }
}
