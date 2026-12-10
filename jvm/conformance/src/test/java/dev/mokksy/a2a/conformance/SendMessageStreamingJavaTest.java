package dev.mokksy.a2a.conformance;

import static dev.mokksy.a2a.client.A2AClient_jvmKt.sendStreamingMessageAsJavaFlow;
import static org.assertj.core.api.Assertions.assertThat;

import dev.mokksy.a2a.client.A2AClient;
import dev.mokksy.a2a.client.A2AClientFactory;
import dev.mokksy.aimocks.a2a.model.Message;
import dev.mokksy.aimocks.a2a.model.Part;
import dev.mokksy.aimocks.a2a.model.Role;
import dev.mokksy.aimocks.a2a.model.SendMessageParams;
import dev.mokksy.aimocks.a2a.model.StreamResponse;
import dev.mokksy.client.MokksyServer;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** A2A 1.0.0 SendStreamingMessage consumed from Java through the client's `java.util.concurrent.Flow` adapter. */
class SendMessageStreamingJavaTest {
  static MokksyServer mokksy;

  @BeforeAll
  static void start() {
    mokksy = MokksyServer.start();
  }

  @AfterAll
  static void stop() {
    mokksy.close();
  }

  @Test
  void deliversEveryStubbedEventInOrder() throws Exception {
    var path = "/a2a-" + UUID.randomUUID();
    mokksy.a2a(path).method("SendStreamingMessage").replyEvents(List.of(
        "{\"statusUpdate\":{\"taskId\":\"t1\",\"contextId\":\"c1\",\"status\":{\"state\":\"TASK_STATE_WORKING\"}}}",
        "{\"artifactUpdate\":{\"taskId\":\"t1\",\"contextId\":\"c1\",\"artifact\":{\"artifactId\":\"a1\",\"parts\":[{\"text\":\"This is a joke\"}]},\"lastChunk\":true}}",
        "{\"statusUpdate\":{\"taskId\":\"t1\",\"contextId\":\"c1\",\"status\":{\"state\":\"TASK_STATE_COMPLETED\"}}}"));
    A2AClient client = A2AClientFactory.create(mokksy.baseUrl() + path);
    var params = new SendMessageParams(
        new Message("m1", Role.USER, List.of(Part.Companion.text("Tell me a joke")), null, null, null, null, null),
        null, null, null);

    var received = new CopyOnWriteArrayList<StreamResponse>();
    var done = new CompletableFuture<Void>();
    var executor = Executors.newSingleThreadExecutor();
    try {
      sendStreamingMessageAsJavaFlow(client, params, executor, 64).subscribe(new Flow.Subscriber<>() {
        public void onSubscribe(Flow.Subscription s) { s.request(Long.MAX_VALUE); }
        public void onNext(StreamResponse item) { received.add(item); }
        public void onError(Throwable t) { done.completeExceptionally(t); }
        public void onComplete() { done.complete(null); }
      });
      done.get(10, TimeUnit.SECONDS);
    } finally {
      executor.shutdownNow();
      client.close();
    }

    assertThat(received).hasSize(3);
    assertThat(received.get(0).getStatusUpdate().getStatus().getState().name()).isEqualTo("TASK_STATE_WORKING");
    assertThat(received.get(1).getArtifactUpdate().getArtifact().getParts().get(0).getText()).isEqualTo("This is a joke");
    assertThat(received.get(2).getStatusUpdate().getStatus().getState().name()).isEqualTo("TASK_STATE_COMPLETED");
    mokksy.verifyNoUnexpectedRequests();
  }
}
