package dev.mokksy.server;

import java.util.concurrent.TimeUnit;

record LocalServer(Process process, String baseUrl) implements Server {
  @Override
  public void close() {
    process.destroy();
    try {
      if (!process.waitFor(2, TimeUnit.SECONDS)) {
        process.destroyForcibly();
      }
    } catch (InterruptedException e) {
      process.destroyForcibly();
      Thread.currentThread().interrupt();
    }
  }
}
