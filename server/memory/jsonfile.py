"""One JSON file on disk, safe to hand-edit while the server runs.

- Writes are atomic: data goes to a temp file that then replaces the real
  one, so a crash mid-write can't leave a half-written file.
- The previous version is kept as ``<name>.json.bak``.
- If you edit the file by hand, the change is picked up on the next read.
- If a hand edit breaks the JSON, the last good copy stays in use and writes
  to that file are refused (so your edit isn't overwritten) until it's fixed.
"""

from __future__ import annotations

import copy
import json
import logging
import os
import shutil
from pathlib import Path
from typing import Any

log = logging.getLogger(__name__)


class MemoryFileError(RuntimeError):
    """A memory file is unreadable or can't be written."""


class JsonFile:
    def __init__(self, path: Path, default: dict[str, Any]) -> None:
        self.path = path
        self._default = default
        self._data: dict[str, Any] | None = None
        self._mtime: int | None = None
        self.broken: str | None = None

    def read(self) -> dict[str, Any]:
        """Current contents. Treat the result as read-only; use ``write``."""
        try:
            mtime = self.path.stat().st_mtime_ns
        except FileNotFoundError:
            if self._mtime is not None or self._data is None:
                self._data, self._mtime, self.broken = copy.deepcopy(self._default), None, None
            return self._data
        if mtime != self._mtime:
            try:
                data = json.loads(self.path.read_text(encoding="utf-8"))
                if not isinstance(data, dict):
                    raise ValueError("top level must be a JSON object")
            except ValueError as exc:
                self.broken = f"{self.path} is not valid JSON ({exc}); fix it or restore {self.path.name}.bak"
                if self._data is None:
                    raise MemoryFileError(self.broken) from exc
                log.error("%s — using the last good copy, writes paused", self.broken)
                self._mtime = mtime  # don't re-parse until it changes again
                return self._data
            for key, value in self._default.items():
                data.setdefault(key, copy.deepcopy(value))
            self._data, self._mtime, self.broken = data, mtime, None
        return self._data

    def write(self, data: dict[str, Any]) -> None:
        if self.broken:
            raise MemoryFileError(self.broken)
        self.path.parent.mkdir(parents=True, exist_ok=True)
        tmp = self.path.with_name(self.path.name + ".tmp")
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(data, f, indent=2, ensure_ascii=False)
            f.write("\n")
            f.flush()
            os.fsync(f.fileno())
        os.chmod(tmp, 0o600)
        if self.path.exists():
            shutil.copy2(self.path, self.path.with_name(self.path.name + ".bak"))
        os.replace(tmp, self.path)
        self._data = data
        self._mtime = self.path.stat().st_mtime_ns
