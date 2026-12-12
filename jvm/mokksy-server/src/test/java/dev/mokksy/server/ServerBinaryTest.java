package dev.mokksy.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ServerBinaryTest {
  @Test
  @DisabledOnOs(OS.WINDOWS)
  void findsTheCargoBuildAboveTheWorkingDirectory(@TempDir Path repo) throws IOException {
    // [JAVA-11]
    var binary = Files.createDirectories(repo.resolve("rust/target/debug")).resolve("mokksy");
    Files.createFile(binary);
    assertThat(binary.toFile().setExecutable(true)).isTrue();
    var module = Files.createDirectories(repo.resolve("jvm/mokksy-client"));

    assertThat(ServerBinary.cargoBuild(module)).contains(binary.toString());
  }

  @Test
  void findsNoCargoBuildOutsideARepository(@TempDir Path empty) {
    // [JAVA-11]
    assertThat(ServerBinary.cargoBuild(empty)).isEmpty();
  }

  @Test
  @DisabledOnOs(OS.WINDOWS)
  void unpacksTheBinaryFromTheClasspathAsExecutable(@TempDir Path jar) throws IOException {
    // [JAVA-11]
    var platform = ServerBinary.platform(System.getProperty("os.name"), System.getProperty("os.arch"));
    var entry = Files.createDirectories(jar.resolve("dev/mokksy/bin/" + platform)).resolve("mokksy");
    Files.writeString(entry, "binary");

    try (var loader = new URLClassLoader(new URL[] {jar.toUri().toURL()}, null)) {
      var unpacked = Path.of(ServerBinary.unpack(loader).orElseThrow());

      assertThat(unpacked).hasContent("binary").isExecutable();
    }
  }

  @Test
  void isEmptyWithoutABinaryForThePlatform() throws IOException {
    // [JAVA-11]
    try (var loader = new URLClassLoader(new URL[0], null)) {
      assertThat(ServerBinary.unpack(loader)).isEmpty();
    }
  }

  @ParameterizedTest
  @CsvSource({
    "Linux, amd64, linux-x86_64",
    "Linux, aarch64, linux-aarch64",
    "Mac OS X, x86_64, macos-x86_64",
    "Mac OS X, aarch64, macos-aarch64",
    "Windows 11, amd64, windows-x86_64",
    "Windows 11, aarch64, windows-aarch64",
  })
  void namesThePlatformLikeTheJarFolders(String os, String arch, String expected) {
    assertThat(ServerBinary.platform(os, arch)).isEqualTo(expected);
  }
}
