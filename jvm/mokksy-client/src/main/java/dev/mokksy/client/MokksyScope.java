package dev.mokksy.client;

import dev.mokksy.server.Server;
import java.net.http.HttpClient;

/** A test's isolated view of a Mokksy server. Closing it clears its stubs and journal. */
public final class MokksyScope extends MokksyClient {
  MokksyScope(Server server, HttpClient http, String scope) { super(server, http, scope); }
}
