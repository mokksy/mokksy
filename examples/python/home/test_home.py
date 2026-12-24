import runpy
from pathlib import Path

import pytest


@pytest.mark.parametrize("script", ["simple_post", "streaming_response", "multipart_file_upload", "failure_simulation", "openai_chat_completion"])
def test_home_example_runs(script: str) -> None:
    # [CLIENT-20, SRV-73]
    runpy.run_path(str(Path(__file__).with_name(f"{script}.py")))
