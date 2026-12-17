"""Builds the wheel and checks it in a fresh venv outside the checkout (needs network, cargo, uv)."""

import json
import os
import shutil
import subprocess
import sys
import tomllib
from pathlib import Path

import pytest

pytestmark = pytest.mark.skipif(os.environ.get("MOKKSY_PACKAGE_TEST") != "1", reason="set MOKKSY_PACKAGE_TEST=1")

MATURIN = ("uvx", "--from", "maturin>=1.9,<2", "maturin")

PYTHON_DIR = Path(__file__).resolve().parent.parent
CARGO_VERSION: str = tomllib.loads((PYTHON_DIR.parent / "rust" / "Cargo.toml").read_text())["workspace"]["package"][
    "version"
]


def run(*args: str | Path, cwd: Path, **env: str) -> str:
    environment = {k: v for k, v in os.environ.items() if k != "MOKKSY_BIN"} | env
    done = subprocess.run(
        [str(a) for a in args], check=False, cwd=cwd, env=environment, capture_output=True, text=True, timeout=900
    )
    assert done.returncode == 0, f"{args}\n{done.stdout}\n{done.stderr}"
    return done.stdout


@pytest.fixture(scope="module")
def wheel(tmp_path_factory: pytest.TempPathFactory) -> Path:
    if prebuilt := os.environ.get("MOKKSY_WHEEL"):
        return Path(prebuilt).resolve()
    out = tmp_path_factory.mktemp("wheels")
    run(*MATURIN, "build", "--release", "-o", out, cwd=PYTHON_DIR)
    (built,) = out.glob("mokksy-*.whl")
    return built


@pytest.fixture(scope="module")
def venv_python(wheel: Path, tmp_path_factory: pytest.TempPathFactory) -> Path:
    root = tmp_path_factory.mktemp("venv-root")
    venv = root / "venv"
    run("uv", "venv", "--python", sys.executable, venv, cwd=root)
    python = venv / ("Scripts/python.exe" if sys.platform == "win32" else "bin/python")
    run("uv", "pip", "install", "--exclude-newer", "7 days", "--python", python, wheel, cwd=root)
    return python


def test_wheel_version_is_pep440_form_of_cargo_version(venv_python: Path, tmp_path: Path) -> None:
    # [PY-11]
    out = run(venv_python, "-c", "import importlib.metadata as m; print(m.version('mokksy'))", cwd=tmp_path)
    # semver prerelease "1.2.3-rc.1" becomes PEP 440 "1.2.3rc1"
    assert out.strip() == CARGO_VERSION.replace("-alpha.", "a").replace("-beta.", "b").replace("-rc.", "rc")


def test_installed_executable_reports_cargo_version(venv_python: Path, tmp_path: Path) -> None:
    # [PY-12]
    exe = venv_python.parent / ("mokksy.exe" if sys.platform == "win32" else "mokksy")
    assert run(exe, "--version", cwd=tmp_path).strip() == f"mokksy {CARGO_VERSION}"


def test_server_starts_from_installed_wheel_without_pytest_or_mokksy_bin(venv_python: Path, tmp_path: Path) -> None:
    # [PY-12, PY-60]
    run(venv_python, "-c", "from mokksy import MokksyServer; MokksyServer.start().close()", cwd=tmp_path)


def test_pytest_plugin_registered_as_entry_point(venv_python: Path, tmp_path: Path) -> None:
    # [PY-60]
    code = "import importlib.metadata as m; print([e.value for e in m.entry_points(group='pytest11')])"
    assert "mokksy.pytest_plugin" in run(venv_python, "-c", code, cwd=tmp_path)


def test_installed_package_passes_pyright_strict(venv_python: Path, tmp_path: Path) -> None:
    # [PY-2]
    shutil.copy(PYTHON_DIR / "tests" / "typecheck" / "representative.py", tmp_path)
    (tmp_path / "pyrightconfig.json").write_text(json.dumps({"typeCheckingMode": "strict", "pythonVersion": "3.13"}))
    run(sys.executable, "-m", "pyright", "--pythonpath", venv_python, "representative.py", cwd=tmp_path)
