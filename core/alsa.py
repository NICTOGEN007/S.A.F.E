"""Quiet the ALSA/JACK messages PortAudio prints on Linux."""

from __future__ import annotations

import os
from contextlib import contextmanager


@contextmanager
def suppress_alsa_errors():
    """Silence noisy ALSA/JACK stderr spam that PortAudio prints on Linux
    when it probes for devices/backends that don't exist (harmless)."""
    devnull = os.open(os.devnull, os.O_WRONLY)
    old_stderr = os.dup(2)
    os.dup2(devnull, 2)
    try:
        yield
    finally:
        os.dup2(old_stderr, 2)
        os.close(devnull)
        os.close(old_stderr)
