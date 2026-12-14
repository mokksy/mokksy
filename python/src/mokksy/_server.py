import atexit
import logging
import os
import queue
import shutil
import subprocess
import sys
import sysconfig
import threading
from pathlib import Path
from typing import IO

from mokksy._client import MokksyClient, require_http_url
from mokksy._duration import to_ms
from mokksy._errors import MokksyError

_LISTENING = "MOKKSY_LISTENING "
_EXE = "mokksy.exe" if sys.platform == "win32" else "mokksy"
_log = logging.getLogger("mokksy.server")


class MokksyServer(MokksyClient):
    """A local `mokksy` process and the client that controls it. Closing it stops the process.

    ```python
    with MokksyServer.start() as mokksy:
        mokksy.stub("GET", "/ping").reply_text("pong")
    ```
    """

    @classmethod
    def start(cls, *, binary: str | os.PathLike[str] | None = None, timeout: float = 10.0) -> "MokksyServer":
        """Launches the executable on an ephemeral port and waits up to `timeout` seconds for its readiness line.

        The executable is `binary`, else `MOKKSY_BIN`, else a Cargo build under `rust/target` found from the working
        directory upwards, the wheel's executable, or `mokksy` on `PATH`.
        """
        to_ms(timeout)  # same validation as durations: TypeError / ValueError before anything is launched
        exe = _resolve_binary(binary)
        try:
            proc = subprocess.Popen(
                [exe, "--port", "0", "--exit-on-stdin-eof"],
                stdin=subprocess.PIPE,
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                text=True,
                encoding="utf-8",
                errors="replace",
            )
        except OSError as e:
            raise MokksyError(f"Cannot launch {exe}: {e}") from e
        if proc.stdin is None or proc.stdout is None or proc.stderr is None:  # not reachable with PIPE; narrows types
            raise MokksyError(f"Cannot launch {exe}: standard streams unavailable")
        first_line: queue.Queue[str | None] = queue.Queue()
        threads = [
            threading.Thread(target=_read_stdout, args=(proc.stdout, first_line), daemon=True),
            threading.Thread(target=_forward_logs, args=(proc.stderr,), daemon=True),
        ]
        for t in threads:
            t.start()
        try:
            root = _await_root(exe, proc, first_line, timeout)
        except BaseException:  # includes KeyboardInterrupt: never leak the child
            _abort(proc, threads)
            raise
        atexit.register(proc.stdin.close)  # closing stdin makes the server exit (SRV-4)
        return cls(root, stop=lambda: _stop(proc))


def _await_root(exe: str, proc: subprocess.Popen[str], first_line: queue.Queue[str | None], timeout: float) -> str:
    try:
        line = first_line.get(timeout=min(timeout, threading.TIMEOUT_MAX))
    except queue.Empty:
        raise MokksyError(f"{exe} did not report a listening address within {timeout}s") from None
    if line is None:
        raise MokksyError(f"{exe} closed its output before listening (exit code {proc.poll()})")
    if not line.startswith(_LISTENING):
        raise MokksyError(f"{exe} sent an invalid readiness line: {line.rstrip()!r}")
    root = line.removeprefix(_LISTENING).strip()
    try:
        require_http_url(root)
    except ValueError as e:
        raise MokksyError(f"{exe} reported an invalid listening address: {e}") from e
    return root


def _resolve_binary(binary: str | os.PathLike[str] | None) -> str:
    if binary is not None:
        return os.fspath(binary)
    if override := os.environ.get("MOKKSY_BIN"):
        return override
    for directory in (Path.cwd(), *Path.cwd().parents):
        for profile in ("debug", "release"):
            if (candidate := directory / "rust" / "target" / profile / _EXE).is_file():
                return str(candidate)
    if (wheel := Path(sysconfig.get_path("scripts")) / _EXE).is_file():
        return str(wheel)
    if found := shutil.which("mokksy"):
        return found
    raise MokksyError("Cannot find the mokksy executable: pass binary=..., set MOKKSY_BIN, or install it on PATH")


def _read_stdout(stream: IO[str], first_line: queue.Queue[str | None]) -> None:
    with stream:
        first_line.put(stream.readline() or None)
        for _ in stream:  # keep draining so the pipe never fills
            pass


def _forward_logs(stream: IO[str]) -> None:
    with stream:
        for line in stream:
            _log.info(line.rstrip())


def _abort(proc: subprocess.Popen[str], threads: list[threading.Thread]) -> None:
    proc.kill()
    proc.wait()
    for t in threads:
        t.join(timeout=1)
    if proc.stdin:
        proc.stdin.close()


def _stop(proc: subprocess.Popen[str]) -> None:
    if proc.stdin:
        atexit.unregister(proc.stdin.close)
        proc.stdin.close()
    proc.terminate()
    try:
        proc.wait(timeout=5)
    except subprocess.TimeoutExpired:
        proc.kill()
        proc.wait()
