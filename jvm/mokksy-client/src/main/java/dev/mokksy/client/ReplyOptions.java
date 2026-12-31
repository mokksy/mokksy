package dev.mokksy.client;

/**
 * Options of a reply that only takes a delay.
 *
 * <pre>{@code
 * mokksy.get("/slow").replyText("ok");
 * mokksy.mcp().method("tools/call").replyToolText("Sunny", r -> r.delay(Duration.ofSeconds(1)));
 * }</pre>
 */
public final class ReplyOptions extends ReplyFields<ReplyOptions> {
  ReplyOptions() {}
}
