"""`litert-torch` CLI with the tensorflow-schema shim applied first (see litert_shim.py).
Usage: python -m common.litert_cli export_hf --model=... (same arguments as the litert-torch command)."""
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from common import litert_shim  # noqa: E402

litert_shim.install()
from litert_torch.cli import main  # noqa: E402

if __name__ == "__main__":
    sys.exit(main())
