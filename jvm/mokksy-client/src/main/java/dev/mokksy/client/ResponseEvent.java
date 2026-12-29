package dev.mokksy.client;

import com.google.gson.JsonObject;

/** A {@code response}: the reply handed to the HTTP library, which does not prove the client got it. Its
 * {@link #status()} is never {@code null}; its body is kept only if the stub or server records responses. */
public final class ResponseEvent extends Event {
  ResponseEvent(JsonObject wire) {
    super(wire);
  }
}
