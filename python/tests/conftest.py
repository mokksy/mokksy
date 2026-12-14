import stat
import sys
import textwrap
import threading
from collections.abc import Callable, Iterator
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import pytest

from fake_admin import FakeAdmin

# Dev loads the plugin explicitly; the pytest11 entry point (same name) needs an installed wheel.
pytest_plugins = ["mokksy.pytest_plugin", "pytester"]


@pytest.fixture
def fake_script(tmp_path: Path) -> Callable[[str], Path]:
    """Writes an executable Python script standing in for the `mokksy` binary."""
    if sys.platform == "win32":
        pytest.skip("shebang scripts")

    def make(body: str) -> Path:
        path = tmp_path / "fake-mokksy"
        path.write_text(f"#!{sys.executable}\n" + textwrap.dedent(body))
        path.chmod(path.stat().st_mode | stat.S_IEXEC)
        return path

    return make


@pytest.fixture
def fake_admin() -> Iterator[Callable[[dict[str, int]], str]]:
    """Starts a stdlib HTTP server answering `{path: status}` (default 200) and returns its base URL."""
    servers: list[ThreadingHTTPServer] = []

    def start(statuses: dict[str, int]) -> str:
        class Handler(BaseHTTPRequestHandler):
            def do_GET(self) -> None:
                self._answer()

            def do_POST(self) -> None:
                self._answer()

            def _answer(self) -> None:
                body = b'{"error":"fake failure"}'
                self.send_response(statuses.get(self.path.split("?")[0], 200))
                self.send_header("content-length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def log_message(self, format: str, *args: object) -> None:
                pass

        server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        servers.append(server)
        return f"http://127.0.0.1:{server.server_port}"

    yield start
    for s in servers:
        s.shutdown()
        s.server_close()


@pytest.fixture
def fake_registry() -> FakeAdmin:
    return FakeAdmin()
