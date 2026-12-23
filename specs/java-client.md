# Java client

These requirements cover `jvm/mokksy-client` and its JVM launcher in `jvm/mokksy-server`. [Shared client contract](clients.md) · [AI-Mocks provider contract](ai-mocks.md)

## Dependencies

- **JAVA-1** MUST — Work without a Kotlin runtime. (manual)

## Local server

- **JAVA-10** MUST — `start()` runs a local server on a free port and returns once it listens.
- **JAVA-11** MUST — Apply CLIENT-13 with `-Dmokksy.bin` taking precedence over `MOKKSY_BIN` when no binary argument is supplied. For default lookup, search `rust/target/{debug,release}` in the working directory or a parent, then the bundled executable, then `mokksy` on `PATH`.
- **JAVA-12** MUST — Throw `IllegalStateException` when the chosen binary cannot be launched or prints unexpected startup output.
- **JAVA-13** MUST — Forward the server's request log to `System.err`.
- **JAVA-14** MUST — Not leave a started server running after the JVM exits (SRV-4).

## Plain HTTP

- **JAVA-15** MUST — `stub(method, path)` also offers `replyJson(status, body)`, an `application/json` body reply, and `replyHeader(name, value)`, which adds a response header to whichever reply follows. A header passed to `reply` wins over the same name.
