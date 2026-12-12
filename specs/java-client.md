# Java client

Requirements for `jvm/mokksy-client`, including the launcher in `jvm/mokksy-server`. Written from the implementation
as of 2026-12-10. Both clients implement the [shared client contract](clients.md) and [AI-Mocks provider contract](ai-mocks.md).

## Dependencies

- **JAVA-1** MUST — Work without a Kotlin runtime. (manual)

## Start and connect

- **JAVA-10** MUST — `start()` runs a local server on a free port and returns once it listens.
- **JAVA-11** MUST — Pick the binary from the first of: `-Dmokksy.bin` or `MOKKSY_BIN`; `rust/target/{debug,release}` in the working directory or a parent; the copy in the jar; `mokksy` on `PATH`.
- **JAVA-12** MUST — Throw `IllegalStateException` when the chosen binary cannot be launched or prints unexpected startup output.
- **JAVA-13** MUST — Forward the server's request log to `System.err`.
- **JAVA-14** MUST — Not leave a started server running after the JVM exits (SRV-4).
- ~~**JAVA-15** MUST — `connect(url)` checks health with a 5 s timeout and throws `IllegalStateException` when the check fails.~~
- ~~**JAVA-16** MUST — `close()` stops a server this client started.~~
- ~~**JAVA-17** MUST — `close()` leaves a connected remote server running.~~

## Streams

- **JAVA-62** MUST — `awaitLiveStream` also throws `IllegalStateException` when a server response stalls (CLIENT-62).
