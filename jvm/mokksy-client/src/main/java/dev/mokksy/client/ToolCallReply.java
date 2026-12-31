package dev.mokksy.client;

import com.google.gson.JsonObject;
import java.util.Map;
import java.util.Objects;

/**
 * A reply that can call tools.
 *
 * @param <O> the reply type itself
 */
public abstract class ToolCallReply<O extends ToolCallReply<O>> extends ReplyFields<O> {
  protected ToolCallReply() {}

  /** Adds a tool call without arguments. */
  public O toolCall(String name) {
    return toolCall(name, Map.of());
  }

  /** Adds a tool call with native JSON object arguments. */
  public O toolCall(String name, Map<String, ?> arguments) {
    return toolCall(name, arguments, null);
  }

  /** Adds a tool call with an explicit identifier; {@code null} leaves it to the server. */
  public O toolCall(String name, Map<String, ?> arguments, String id) {
    var call = new JsonObject();
    call.addProperty("name", Objects.requireNonNull(name));
    call.add("arguments", tree(Objects.requireNonNull(arguments)));
    if (id != null) call.addProperty("id", id);
    return add("toolCalls", call);
  }
}
