package dev.mokksy.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class McpTest {
  MokksyClient mokksy;
  static final HttpClient http = HttpClient.newHttpClient();

  @BeforeEach
  void start() {
    mokksy = Mokksy.shared().scope();
  }

  @AfterEach
  void stop() {
    mokksy.close();
  }

  private JsonNode json(String text) throws Exception {
    return new ObjectMapper().readTree(text);
  }

  private HttpResponse<String> rpc(String path, int id, String method, String params) throws Exception {
    var body = "{\"jsonrpc\":\"2.0\",\"id\":" + id + ",\"method\":\"" + method + "\",\"params\":" + params + "}";
    return http.send(HttpRequest.newBuilder(URI.create(mokksy.baseUrl() + path))
        .header("content-type", "application/json").header("accept", "application/json, text/event-stream")
        .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void toolsAreMatchedByNameAndEchoTheRequestId() throws Exception {
    // [SRV-88, CLIENT-20]
    var path = "/mcp-" + UUID.randomUUID();
    mokksy.mcp(path).method("tools/call").toolName("weather").replyToolText("Sunny");
    mokksy.mcp(path).method("tools/call").toolName("time").replyToolText("Noon");

    var weather = json(rpc(path, 41, "tools/call", "{\"name\":\"weather\",\"arguments\":{}}").body());
    assertThat(weather).isEqualTo(json(
        "{\"jsonrpc\":\"2.0\",\"id\":41,\"result\":{\"content\":[{\"type\":\"text\",\"text\":\"Sunny\"}],\"isError\":false}}"));
    var time = json(rpc(path, 42, "tools/call", "{\"name\":\"time\"}").body());
    assertThat(time.at("/id").asInt()).isEqualTo(42);
    assertThat(time.at("/result/content/0/text").asText()).isEqualTo("Noon");
  }

  @Test
  void listsResultErrorAndSse() throws Exception {
    // [SRV-88, CLIENT-20]
    var path = "/mcp-" + UUID.randomUUID();
    mokksy.mcp(path).method("tools/list").replyResult(Map.of("tools", List.of(Map.of("name", "weather", "inputSchema", Map.of("type", "object")))));
    mokksy.mcp(path).method("resources/read").resourceUri("file:///missing").replyRpcError(-32002, "Resource not found");
    mokksy.mcp(path).method("prompts/get").promptName("greet").replyResultAsSse(Map.of("messages", List.of()));

    assertThat(json(rpc(path, 1, "tools/list", "{}").body()).at("/result/tools/0/name").asText()).isEqualTo("weather");
    assertThat(json(rpc(path, 2, "resources/read", "{\"uri\":\"file:///missing\"}").body())).isEqualTo(
        json("{\"jsonrpc\":\"2.0\",\"id\":2,\"error\":{\"code\":-32002,\"message\":\"Resource not found\"}}"));
    var sse = rpc(path, 3, "prompts/get", "{\"name\":\"greet\"}");
    assertThat(sse.headers().firstValue("content-type")).hasValueSatisfying(v -> assertThat(v).startsWith("text/event-stream"));
    assertThat(sse.body()).startsWith("event: message\ndata: ");
    assertThat(json(sse.body().substring("event: message\ndata: ".length())).at("/id").asInt()).isEqualTo(3);
    mokksy.verifyNoUnexpectedRequests();
  }
}
