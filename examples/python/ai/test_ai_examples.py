import runpy
from pathlib import Path

import pytest


@pytest.mark.parametrize("script", ["openai", "anthropic", "gemini", "ollama", "protocol"])
def test_page_examples_run(script: str) -> None:
    # [CLIENT-20, CLIENT-23]
    runpy.run_path(str(Path(__file__).with_name(f"{script}_examples.py")))
