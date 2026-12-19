import logging
import math
import os
import queue
import subprocess
import sys
import threading
import time
from collections.abc import Callable
from pathlib import Path
from typing import cast

import httpx
import pytest

from mokksy import MokksyError, MokksyServer
from mokksy._server import _await_root, _resolve_binary

FakeScript = Callable[[str], Path]
SRC = str(Path(__file__).parent.parent / "src")


def test_start_returns_base_url_from_readiness_line() -> None:
    # [PY-20, SRV-2, PY-1]
    with MokksyServer.start() as server:
        assert server.base_url.startswith("http://")
        assert httpx.get(f"{server.base_url}/__mokksy/health").is_success


def test_binary_accepts_str_and_path(monkeypatch: pytest.MonkeyPatch) -> None:
    # [PY-21]
    resolved = _resolve_binary(None)
    monkeypatch.delenv("MOKKSY_BIN", raising=False)
    for binary in (resolved, Path(resolved)):
        with MokksyServer.start(binary=binary) as server:
            assert httpx.get(f"{server.base_url}/__mokksy/health").is_success


def test_explicit_binary_beats_mokksy_bin(monkeypatch: pytest.MonkeyPatch) -> None:
    # [CLIENT-13]
    good = _resolve_binary(None)
    monkeypatch.setenv("MOKKSY_BIN", "/no/such/mokksy")
    with MokksyServer.start(binary=good):
        pass


def test_bogus_mokksy_bin_fails_without_fallback(monkeypatch: pytest.MonkeyPatch) -> None:
    # [CLIENT-13]
    monkeypatch.setenv("MOKKSY_BIN", "/no/such/mokksy")
    with pytest.raises(MokksyError, match="/no/such/mokksy"):
        MokksyServer.start()


def test_missing_executable_names_it() -> None:
    # [PY-22]
    with pytest.raises(MokksyError, match="/missing/exe"):
        MokksyServer.start(binary="/missing/exe")


def test_exit_before_readiness(fake_script: FakeScript) -> None:
    # [PY-22]
    with pytest.raises(MokksyError, match="closed its output before listening"):
        MokksyServer.start(binary=fake_script("import sys; sys.exit(3)"))


def test_invalid_readiness_line_reaps_child(fake_script: FakeScript, tmp_path: Path) -> None:
    # [PY-22]
    script = fake_script(f"""
        import os, time
        open({str(tmp_path / "pid")!r}, "w").write(str(os.getpid()))
        print("hello", flush=True)
        time.sleep(60)
    """)
    with pytest.raises(MokksyError, match="invalid readiness"):
        MokksyServer.start(binary=script)
    _assert_gone(int((tmp_path / "pid").read_text()))


def test_startup_deadline_reaps_child(fake_script: FakeScript, tmp_path: Path) -> None:
    # [PY-22]
    script = fake_script(f"""
        import os, time
        open({str(tmp_path / "pid")!r}, "w").write(str(os.getpid()))
        time.sleep(60)
    """)
    with pytest.raises(MokksyError, match="did not report"):
        MokksyServer.start(binary=script, timeout=0.5)
    _assert_gone(int((tmp_path / "pid").read_text()))


def test_server_logs_reach_python_logging(caplog: pytest.LogCaptureFixture) -> None:
    # [PY-23]
    root_handlers = list(logging.getLogger().handlers)
    caplog.set_level(logging.INFO, logger="mokksy.server")
    with MokksyServer.start() as server:
        httpx.get(f"{server.base_url}/logged")
        deadline = time.monotonic() + 5
        while not _logged("/logged", caplog) and time.monotonic() < deadline:
            time.sleep(0.05)
    assert _logged("/logged", caplog), "no server log line mentioning /logged forwarded"
    assert logging.getLogger().handlers == root_handlers


@pytest.mark.parametrize("timeout", [-1, math.inf, math.nan])
def test_invalid_timeout_is_rejected_before_launch(timeout: float) -> None:
    # [PY-43]
    with pytest.raises(ValueError):
        MokksyServer.start(binary="/missing/exe", timeout=timeout)


def test_huge_timeout_does_not_overflow_the_wait() -> None:
    # [PY-43]
    line: queue.Queue[str | None] = queue.Queue()
    threading.Timer(0.1, line.put, ["MOKKSY_LISTENING http://127.0.0.1:1\n"]).start()
    assert _await_root("exe", cast("subprocess.Popen[str]", None), line, 1e300) == "http://127.0.0.1:1"


def test_invalid_listening_address_reaps_child(fake_script: FakeScript, tmp_path: Path) -> None:
    # [PY-22]
    script = fake_script(f"""
        import os, time
        open({str(tmp_path / "pid")!r}, "w").write(str(os.getpid()))
        print("MOKKSY_LISTENING ", flush=True)
        time.sleep(60)
    """)
    with pytest.raises(MokksyError, match="invalid listening address"):
        MokksyServer.start(binary=script)
    _assert_gone(int((tmp_path / "pid").read_text()))


def test_undecodable_output_does_not_break_startup(fake_script: FakeScript) -> None:
    # [PY-22]
    script = fake_script("""
        import sys, time
        sys.stderr.buffer.write(b"\\xff\\xfe bad bytes\\n"); sys.stderr.flush()
        print("MOKKSY_LISTENING http://127.0.0.1:9", flush=True)
        time.sleep(60)
    """)
    with MokksyServer.start(binary=script) as server:
        assert server.base_url == "http://127.0.0.1:9"


def test_server_stops_when_parent_exits() -> None:
    # [PY-23, SRV-4]
    code = "from mokksy import MokksyServer; print(MokksyServer.start().base_url)"
    out = subprocess.run(
        [sys.executable, "-c", code],
        capture_output=True,
        text=True,
        check=True,
        env={**os.environ, "PYTHONPATH": SRC},
        timeout=30,
    )
    url = out.stdout.strip()
    deadline = time.monotonic() + 5
    while time.monotonic() < deadline:
        try:
            httpx.get(f"{url}/__mokksy/health", timeout=0.5)
        except httpx.TransportError:
            return
        time.sleep(0.1)
    pytest.fail("server still running after parent exit")


def test_close_twice_stops_the_server() -> None:
    # [PY-24, CLIENT-11]
    server = MokksyServer.start()
    url = server.base_url
    server.close()
    server.close()
    with pytest.raises(httpx.TransportError):
        httpx.get(f"{url}/__mokksy/health", timeout=1)


def test_with_closes_on_exception_and_propagates() -> None:
    # [PY-24]
    url = ""
    with pytest.raises(KeyError), MokksyServer.start() as server:
        url = server.base_url
        _raise_key_error("boom")
    with pytest.raises(httpx.TransportError):
        httpx.get(f"{url}/__mokksy/health", timeout=1)


def _raise_key_error(message: str):  # unannotated: a visible raise makes CodeQL flag the code after pytest.raises
    raise KeyError(message)


def _logged(text: str, caplog: pytest.LogCaptureFixture) -> bool:
    return any(text in record.getMessage() for record in caplog.records)


def _assert_gone(pid: int) -> None:
    deadline = time.monotonic() + 5
    while time.monotonic() < deadline:
        try:
            os.kill(pid, 0)
        except ProcessLookupError:
            return
        time.sleep(0.05)
    pytest.fail(f"process {pid} still alive")
