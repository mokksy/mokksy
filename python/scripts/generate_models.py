"""Regenerates src/mokksy/_admin_models.py from the admin OpenAPI spec.

uv run --group generate python scripts/generate_models.py          # rewrite
uv run --group generate python scripts/generate_models.py --check  # exit 1 on drift
"""

import importlib.metadata
import re
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SPEC = ROOT.parent / "rust/crates/mokksy-client/openapi.yaml"
TARGET = ROOT / "src/mokksy/_admin_models.py"
HEADER = (
    "# Generated from rust/crates/mokksy-client/openapi.yaml by scripts/generate_models.py"
    f" (datamodel-code-generator {importlib.metadata.version('datamodel-code-generator')}). DO NOT EDIT.\n"
)


def generate(out: Path) -> None:
    subprocess.run(
        [
            sys.executable, "-m", "datamodel_code_generator",
            "--input", str(SPEC),
            "--input-file-type", "openapi",
            "--output-model-type", "dataclasses.dataclass",
            "--target-python-version", "3.13",
            "--use-union-operator",
            "--use-standard-collections",
            "--dataclass-arguments", '{"frozen": true, "kw_only": true}',
            "--snake-case-field",
            "--use-schema-description",
            "--use-field-description",
            "--formatters", "builtin",
            "--custom-file-header", HEADER.rstrip("\n"),
            "--output", str(out),
        ],
        check=True,
    )  # fmt: skip
    # Optional fields stay `None` (omitted on the wire): the server applies the spec defaults, clients never send them.
    text = out.read_text()
    text = re.sub(
        r"(\| None) = (?:field\(default_factory=\w+\)|-?[0-9][0-9.e-]*|False|True)$",
        r"\1 = None",
        text,
        flags=re.MULTILINE,
    )
    text = text.replace("from dataclasses import dataclass, field\n", "from dataclasses import dataclass\n")
    out.write_text(text)


def main() -> int:
    with tempfile.TemporaryDirectory() as tmp:
        fresh = Path(tmp) / "_admin_models.py"
        generate(fresh)
        if "--check" in sys.argv[1:]:
            if not TARGET.exists() or TARGET.read_text() != fresh.read_text():
                print(f"{TARGET} is stale: run scripts/generate_models.py", file=sys.stderr)
                return 1
            return 0
        TARGET.write_text(fresh.read_text())
    return 0


if __name__ == "__main__":
    sys.exit(main())
