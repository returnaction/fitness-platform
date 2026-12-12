"""Compatibility entry point. New calls use run-task.py."""
from pathlib import Path
import runpy

if __name__ == "__main__":
    runpy.run_path(str(Path(__file__).with_name("run-task.py")), run_name="__main__")
