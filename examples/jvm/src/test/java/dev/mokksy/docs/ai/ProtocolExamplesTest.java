package dev.mokksy.docs.ai;

import dev.mokksy.client.MokksyServer;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class ProtocolExamplesTest {
    private final MokksyServer mokksy = MokksyServer.shared().scope();

    @AfterEach
    void afterEach() {
        mokksy.close();
    }

    @Test
    void a2a() {
        // [SRV-88, CLIENT-20]
// snips-start: java_a2a_message
mokksy.a2a().method("SendMessage").replyResult("{\"task\":{\"id\":\"t1\"}}");
// snips-end: java_a2a_message

// snips-start: java_a2a_card
mokksy.agentCard("{\"name\":\"Test agent\"}");
// snips-end: java_a2a_card

// snips-start: java_a2a_errors
mokksy.a2a().method("GetTask").replyRpcError(-32001, "Task not found");
// snips-end: java_a2a_errors

// snips-start: java_a2a_stream
mokksy.a2a()
    .method("SendStreamingMessage")
    .delayBetweenChunks(Duration.ofMillis(50))
    .replyEvents(List.of("{\"statusUpdate\":{\"taskId\":\"t1\"}}"));
// snips-end: java_a2a_stream
    }

    @Test
    void mcp() {
        // [CLIENT-20]
// snips-start: java_mcp_stubs
mokksy.mcp().method("tools/call").toolName("weather").replyToolText("Sunny");
mokksy.mcp().method("tools/list").replyResult("{\"tools\":[]}");
mokksy.mcp().method("resources/read").resourceUri("file:///x").replyRpcError(-32002, "Resource not found");
// snips-end: java_mcp_stubs
    }
}
