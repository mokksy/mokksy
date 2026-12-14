import os
import subprocess
import sys
from pathlib import Path

SRC = str(Path(__file__).resolve().parents[1] / "src")


def test_import_works_without_pytest() -> None:
    # [PY-60]
    code = "import sys; sys.modules['pytest'] = None; import mokksy; mokksy.MokksyClient; assert 'mokksy.pytest_plugin' not in sys.modules"
    result = subprocess.run(
        [sys.executable, "-c", code],
        check=False,
        env={**os.environ, "PYTHONPATH": SRC},
        capture_output=True,
        text=True,
    )
    assert result.returncode == 0, result.stderr
