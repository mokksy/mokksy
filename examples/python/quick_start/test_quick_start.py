import runpy
from pathlib import Path


# [CLIENT-30, SRV-73]
def test_quick_start_script_runs() -> None:
    runpy.run_path(str(Path(__file__).with_name("mock_script.py")))
