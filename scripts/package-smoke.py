#!/usr/bin/env python3
"""Build native Python and npm packages and test them outside the checkout."""

import os
import platform
import shutil
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ENV = {key: value for key, value in os.environ.items() if key not in ("MOKKSY_BIN", "MOKKSY_URL", "PYTHONPATH", "CARGO_TARGET_DIR")}


def run(*args, cwd):
    print("+", *args, flush=True)
    subprocess.run(args, cwd=cwd, env=ENV, check=True)


def main():
    systems = {"Linux": "linux", "Darwin": "macos", "Windows": "windows"}
    machines = {"x86_64": "x86_64", "AMD64": "x86_64", "aarch64": "aarch64", "arm64": "aarch64"}
    name = f"{systems.get(platform.system())}-{machines.get(platform.machine())}"
    if name not in {"linux-x86_64", "linux-aarch64", "macos-aarch64", "windows-x86_64"}:
        raise SystemExit(f"Unsupported platform: {name}")
    executable = "mokksy.exe" if platform.system() == "Windows" else "mokksy"
    npm = shutil.which("npm.cmd" if platform.system() == "Windows" else "npm")
    if not npm:
        raise SystemExit("npm is required")

    with tempfile.TemporaryDirectory(prefix="mokksy-package-smoke-") as temporary:
        temp = Path(temporary)
        wheel_dir = temp / "wheels"
        wheel_dir.mkdir()
        run("uvx", "--from", "maturin>=1.9,<2", "maturin", "build", "--release", "--locked", "-o", str(wheel_dir), cwd=ROOT / "python")
        python_project = temp / "python-consumer"
        python_project.mkdir()
        venv = python_project / ".venv"
        run("uv", "venv", "--python", "3.13", str(venv), cwd=python_project)
        python = venv / ("Scripts/python.exe" if platform.system() == "Windows" else "bin/python")
        run("uv", "pip", "install", "--python", str(python), str(next(wheel_dir.glob("*.whl"))), cwd=python_project)
        run(str(python.parent / executable), "--version", cwd=python_project)
        (python_project / "smoke.py").write_text('''\
# [CLIENT-13, PY-12]
import httpx
from mokksy import MokksyServer

with MokksyServer.start() as server:
    stub = server.stub("GET", "/ping").reply_text("pong")
    response = httpx.get(f"{server.base_url}/ping")
    assert response.status_code == 200 and response.text == "pong"
    stub.verify(times=1)
''')
        run(str(python), "smoke.py", cwd=python_project)

        # Maturin built the host release binary; stage it without modifying package sources.
        run(npm, "run", "build", "-w", "mokksy", cwd=ROOT / "typescript")
        source = ROOT / "typescript" / "mokksy"
        package = temp / "package"
        package.mkdir()
        for filename in ("package.json", "README.md"):
            shutil.copy2(source / filename, package)
        shutil.copy2(ROOT / "LICENSE", package)
        shutil.copytree(source / "dist", package / "dist")
        binary_dir = package / "binaries" / name
        binary_dir.mkdir(parents=True)
        shutil.copy2(ROOT / "rust" / "target" / "release" / executable, binary_dir)
        run(npm, "pack", "--ignore-scripts", "--pack-destination", str(temp), cwd=package)
        npm_project = temp / "npm-consumer"
        npm_project.mkdir()
        run(npm, "install", "--no-audit", "--no-fund", str(next(temp.glob("*.tgz"))), cwd=npm_project)
        run(str(npm_project / "node_modules" / "@mokksy" / "mokksy" / "binaries" / name / executable), "--version", cwd=npm_project)
        (npm_project / "smoke.mjs").write_text('''\
// [CLIENT-12, CLIENT-13]
import assert from "node:assert/strict";
import { MokksyClient } from "@mokksy/mokksy";
const client = await MokksyClient.open();
try {
  const stub = await client.openaiChat().model("smoke-model").replyText("pong");
  const response = await fetch(`${client.baseUrl}/v1/chat/completions`, {
    method: "POST", headers: { "content-type": "application/json" },
    body: JSON.stringify({ model: "smoke-model", messages: [{ role: "user", content: "ping" }] }),
  });
  assert.equal(response.status, 200);
  assert.equal((await response.json()).choices[0].message.content, "pong");
  await stub.verify({ times: 1 });
} finally {
  client.close();
}
''')
        run("node", "smoke.mjs", cwd=npm_project)
    print("Python and npm package smoke tests passed")


if __name__ == "__main__":
    main()
