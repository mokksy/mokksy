package dev.mokksy.server;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Finds the native {@code mokksy}; this jar ships it for Linux, macOS and Windows. Run it with
 * {@code java -jar mokksy-server.jar --host 0.0.0.0 --port 4242}, or get its path:
 *
 * <pre>{@code
 * new ProcessBuilder(ServerBinary.path(), "--port", "4242").inheritIO().start();
 * }</pre>
 */
public final class ServerBinary {
  private ServerBinary() {}

  // unpacked once per JVM, on first use
  private static final class Unpacked {
    static final Optional<String> PATH = unpack(ServerBinary.class.getClassLoader());
  }

  /** Starts the binary that {@link #path()} finds on an ephemeral port. */
  public static Server start() {
    return start(path());
  }

  /**
   * Starts the given binary on an ephemeral port and waits until it listens. The server's log of
   * received requests goes to {@link System#err}, so test runners capture it. It is colored if
   * {@code TERM} names a terminal; set {@code NO_COLOR=1} or {@code FORCE_COLOR=1} to override.
   */
  public static Server start(String binary) {
    try {
      var builder = new ProcessBuilder(binary, "--port", "0", "--exit-on-stdin-eof");
      // the server sees a pipe and test JVMs have no terminal, so guess from TERM
      var term = System.getenv("TERM");
      if (term != null && !term.equals("dumb") && System.getenv("CI") == null) {
        builder.environment().putIfAbsent("FORCE_COLOR", "1");
      }
      var process = builder.start();
      forwardLog(process);
      var line = new BufferedReader(new InputStreamReader(process.getInputStream())).readLine();
      if (line == null || !line.startsWith("MOKKSY_LISTENING ")) {
        process.destroy();
        throw new IllegalStateException("Unexpected mokksy startup output: " + line);
      }
      return new LocalServer(process, line.substring("MOKKSY_LISTENING ".length()).trim());
    } catch (IOException e) {
      throw new IllegalStateException(
          "Cannot start " + binary + ". Set -Dmokksy.bin or MOKKSY_BIN to a mokksy binary"
              + " (needed if the temp directory is mounted noexec).",
          e);
    }
  }

  // Redirect.INHERIT would bypass System.err, which is what Gradle and IDEs capture
  private static void forwardLog(Process process) {
    var thread = new Thread(
        () -> new BufferedReader(new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))
            .lines()
            .forEach(line -> System.err.println(line)),
        "mokksy-log");
    thread.setDaemon(true);
    thread.start();
  }

  /**
   * The binary to run, from the first of: {@code -Dmokksy.bin} or {@code $MOKKSY_BIN}; a
   * {@code rust/target/{debug,release}} build in the working directory or above it; the copy in this
   * jar; {@code mokksy} on {@code PATH}.
   */
  public static String path() {
    var configured = System.getProperty("mokksy.bin", System.getenv("MOKKSY_BIN"));
    if (configured != null) {
      return configured;
    }
    return cargoBuild(Path.of("")).or(() -> Unpacked.PATH).orElse("mokksy");
  }

  /** The cargo build in {@code from} or one of its parents. */
  static Optional<String> cargoBuild(Path from) {
    var name = "mokksy" + suffix();
    for (var dir = from.toAbsolutePath(); dir != null; dir = dir.getParent()) {
      for (var profile : new String[] {"debug", "release"}) {
        var candidate = dir.resolve("rust/target/" + profile + "/" + name);
        if (Files.isExecutable(candidate)) {
          return Optional.of(candidate.toString());
        }
      }
    }
    return Optional.empty();
  }

  private static String suffix() {
    return System.getProperty("os.name").startsWith("Windows") ? ".exe" : "";
  }

  /** Runs the server in the foreground, passing the arguments on. */
  public static void main(String[] args) throws IOException, InterruptedException {
    var command = new ArrayList<>(List.of(path()));
    command.addAll(List.of(args));
    var server = new ProcessBuilder(command).inheritIO().start();
    Runtime.getRuntime().addShutdownHook(new Thread(server::destroy));
    System.exit(server.waitFor());
  }

  /** Folder name inside the jar; must match {@code build.gradle.kts} and the CI matrix. */
  static String platform(String osName, String osArch) {
    var os = osName.toLowerCase(Locale.ROOT);
    var system = os.startsWith("windows") ? "windows" : os.startsWith("mac") ? "macos" : "linux";
    var arch = switch (osArch) {
      case "amd64", "x86_64" -> "x86_64";
      case "aarch64", "arm64" -> "aarch64";
      default -> osArch;
    };
    return system + "-" + arch;
  }

  static Optional<String> unpack(ClassLoader loader) {
    var suffix = suffix();
    var platform = platform(System.getProperty("os.name"), System.getProperty("os.arch"));
    var resource = "dev/mokksy/bin/" + platform + "/mokksy" + suffix;
    try (var in = loader.getResourceAsStream(resource)) {
      if (in == null) {
        return Optional.empty();
      }
      var file = Files.createTempFile("mokksy-", suffix);
      file.toFile().deleteOnExit();
      Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
      // jar entries carry no Unix permissions
      if (!file.toFile().setExecutable(true)) {
        throw new IOException("Cannot make " + file + " executable");
      }
      return Optional.of(file.toString());
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot unpack the bundled mokksy", e);
    }
  }
}
