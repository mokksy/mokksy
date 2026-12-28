package dev.mokksy.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A2A 1.0.0 payload shapes (PascalCase methods, TASK_STATE_* enums, no `kind`); the server is version-agnostic. */
class A2ATest {
  MokksyServer mokksy;
  static final HttpClient http = HttpClient.newHttpClient();

  @BeforeEach
  void start() {
    mokksy = MokksyServer.shared().scope();
  }

  @AfterEach
  void stop() {
    mokksy.close();
  }

  private JsonNode json(String text) throws Exception {
    return new ObjectMapper().readTree(text);
  }

  private HttpResponse<String> rpc(String path, String id, String method) throws Exception {
    var body = "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"" + method + "\",\"params\":{}}";
    return http.send(HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + path))
        .header("content-type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build(),
        HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void sendMessageRepliesWithTaskAndEchoesId() throws Exception {
    // [SRV-88, CLIENT-20]
    var path = "/a2a-" + UUID.randomUUID();
    mokksy.a2a(path).method("SendMessage")
        .replyResult("{\"task\":{\"id\":\"t1\",\"contextId\":\"c1\",\"status\":{\"state\":\"TASK_STATE_COMPLETED\"}}}");
    mokksy.a2a(path).method("GetTask").replyRpcError(-32001, "Task not found");

    assertThat(json(rpc(path, "\"req-7\"", "SendMessage").body())).isEqualTo(json(
        "{\"jsonrpc\":\"2.0\",\"id\":\"req-7\",\"result\":{\"task\":{\"id\":\"t1\",\"contextId\":\"c1\","
            + "\"status\":{\"state\":\"TASK_STATE_COMPLETED\"}}}}"));
    assertThat(json(rpc(path, "2", "GetTask").body())).isEqualTo(
        json("{\"jsonrpc\":\"2.0\",\"id\":2,\"error\":{\"code\":-32001,\"message\":\"Task not found\"}}"));
    mokksy.verifyNoUnexpectedRequests();
  }

  @Test
  void streamsWrappedAndBareEvents() throws Exception {
    // [SRV-88, SRV-89, CLIENT-20]
    var path = "/a2a-" + UUID.randomUUID();
    var events = List.of("{\"statusUpdate\":{\"status\":{\"state\":\"TASK_STATE_WORKING\"}}}",
        "{\"statusUpdate\":{\"status\":{\"state\":\"TASK_STATE_COMPLETED\"}}}");
    mokksy.a2a(path).method("SendStreamingMessage").replyEvents(events);
    mokksy.a2a(path).method("SubscribeToTask").bareEvents().replyEvents(events);

    var wrapped = rpc(path, "5", "SendStreamingMessage").body().split("\n\n");
    assertThat(wrapped).hasSize(2);
    assertThat(json(wrapped[0].substring("data: ".length())))
        .isEqualTo(json("{\"jsonrpc\":\"2.0\",\"id\":5,\"result\":" + events.get(0) + "}"));
    var bare = rpc(path, "6", "SubscribeToTask").body().split("\n\n");
    assertThat(json(bare[0].substring("data: ".length()))).isEqualTo(json(events.get(0)));
    mokksy.verifyNoUnexpectedRequests();
  }
}
