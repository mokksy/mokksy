package dev.mokksy.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;

class RemoteServerTest {
  @Test
  void aConnectedClientRegistersStubsAndLeavesTheServerRunning() throws Exception {
    // [CLIENT-11]
    try (var server = MokksyServer.start()) {
      try (var remote = MokksyServer.connect(server.baseUrl() + "/")) {
        remote.register("{\"method\":\"GET\",\"path\":\"/remote\",\"respond\":{\"kind\":\"raw\",\"body\":\"hi\"}}");
      }

      var request = HttpRequest.newBuilder(URI.create(server.baseUrl() + "/remote")).build();
      var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());

      assertThat(response.body()).isEqualTo("hi");
    }
  }

  @Test
  void connectingToNothingFails() throws IOException {
    // [CLIENT-10]
    int port;
    try (var socket = new ServerSocket(0)) {
      port = socket.getLocalPort();
    }
    var url = "http://127.0.0.1:" + port;

    assertThatThrownBy(() -> MokksyServer.connect(url))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Cannot reach mokksy at " + url);
  }
}
