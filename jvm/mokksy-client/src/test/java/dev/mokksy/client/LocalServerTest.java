package dev.mokksy.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.mokksy.server.ServerBinary;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class LocalServerTest {
  private static int status(String baseUrl) throws Exception {
    var request = HttpRequest.newBuilder(URI.create(baseUrl + "/__mokksy/health")).build();
    return HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
  }

  @Test
  void startReturnsOnceTheServerListensOnAFreePort() throws Exception {
    // [JAVA-10]
    try (var first = MokksyServer.start(); var second = MokksyServer.start()) {
      assertThat(status(first.baseUrl())).isEqualTo(200);
      assertThat(status(second.baseUrl())).isEqualTo(200);
      assertThat(URI.create(first.baseUrl()).getPort()).isPositive().isNotEqualTo(URI.create(second.baseUrl()).getPort());
    }
  }

  @Test
  void aBinaryThatCannotBeLaunchedFails() {
    // [JAVA-12, CLIENT-13]
    assertThatThrownBy(() -> MokksyServer.start("/no/such/mokksy"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("/no/such/mokksy");
  }

  @Test
  @DisabledOnOs(OS.WINDOWS)
  void aBinaryWithUnexpectedStartupOutputFails(@TempDir Path dir) throws IOException {
    // [JAVA-12]
    var script = Files.writeString(dir.resolve("fake-mokksy"), "#!/bin/sh\necho hello\n");
    assertThat(script.toFile().setExecutable(true)).isTrue();

    assertThatThrownBy(() -> MokksyServer.start(script.toString()))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Unexpected mokksy startup output: hello");
  }

  /** Starts a server and exits without closing it. */
  public static final class Forgetful {
    public static void main(String[] args) throws IOException {
      System.out.println(MokksyServer.start().baseUrl());
      System.in.read();
    }
  }

  @Test
  @Timeout(60)
  void aServerLeftRunningDiesWithItsJvm() throws Exception {
    // [JAVA-14]
    var java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    var child = new ProcessBuilder(java, "-Dmokksy.bin=" + ServerBinary.path(), "-cp",
        System.getProperty("java.class.path"), Forgetful.class.getName())
        .redirectError(ProcessBuilder.Redirect.INHERIT)
        .start();
    ProcessHandle server = null;
    try {
      var baseUrl = new BufferedReader(new InputStreamReader(child.getInputStream())).readLine();
      assertThat(baseUrl).startsWith("http://");
      server = child.descendants().findFirst().orElseThrow();
      child.getOutputStream().close();
      assertThat(child.waitFor(30, TimeUnit.SECONDS)).isTrue();

      server.onExit().get(10, TimeUnit.SECONDS);
    } finally {
      child.destroyForcibly();
      if (server != null) {
        server.destroyForcibly();
      }
    }
  }
}
