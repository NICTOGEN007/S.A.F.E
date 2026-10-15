"""Shared helper: encode float32 samples as 16-bit WAV."""

from __future__ import annotations

import io

import numpy as np


def to_pcm16(samples: np.ndarray) -> bytes:
    """float32 samples in [-1, 1] -> raw 16-bit little-endian PCM."""
    return (np.clip(samples, -1.0, 1.0) * 32767).astype("<i2").tobytes()


def to_wav_bytes(samples: np.ndarray, sample_rate: int) -> bytes:
    import soundfile as sf

    buffer = io.BytesIO()
    sf.write(buffer, samples, sample_rate, format="WAV", subtype="PCM_16")
    return buffer.getvalue()
