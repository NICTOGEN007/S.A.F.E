"""Records until you stop talking, using Silero VAD to tell speech from noise
(the same approach as plugins/sst.py)."""

from __future__ import annotations

import queue
import time

import numpy as np

from pi_client.providers.recorder.base import OnAudio
from pi_client.providers.recorder.wav import to_pcm16, to_wav_bytes

SAMPLE_RATE = 16000
FRAME_SIZE = 512  # Silero VAD frame size at 16 kHz


class SileroVADRecorder:
    sample_rate = SAMPLE_RATE

    def __init__(
        self,
        listen_timeout_s: float = 8.0,
        max_utterance_s: float = 20.0,
        vad_threshold: float = 0.2,
        pause_s: float = 0.5,
        min_speech_s: float = 0.1,
        pre_roll_frames: int = 10,
        device: int | None = None,
    ) -> None:
        from silero_vad import load_silero_vad

        self._listen_timeout_s = listen_timeout_s
        self._max_utterance_s = max_utterance_s
        self._vad_threshold = vad_threshold
        self._pause_s = pause_s
        self._min_speech_s = min_speech_s
        # Audio kept from just before speech is detected, so the first word isn't clipped.
        self._pre_roll_frames = pre_roll_frames
        self._device = device
        self._model = load_silero_vad(onnx=True)

    def record(self, on_audio: OnAudio | None = None) -> bytes | None:
        import sounddevice as sd
        from silero_vad import VADIterator

        from plugins.wake_word import _suppress_alsa_errors

        vad = VADIterator(
            self._model,
            threshold=self._vad_threshold,
            sampling_rate=SAMPLE_RATE,
            min_silence_duration_ms=int(self._pause_s * 1000),
        )
        frames: "queue.Queue[np.ndarray]" = queue.Queue()

        def _callback(indata, n_frames, time_info, status) -> None:
            frames.put(indata[:, 0].copy())

        pre_roll: list[np.ndarray] = []
        speech: list[np.ndarray] = []
        in_speech = False
        started = time.monotonic()
        speech_started = 0.0

        with _suppress_alsa_errors():
            stream = sd.InputStream(
                samplerate=SAMPLE_RATE,
                channels=1,
                dtype="float32",
                blocksize=FRAME_SIZE,
                device=self._device,
                callback=_callback,
            )
            stream.start()
        try:
            while True:
                now = time.monotonic()
                if not in_speech and now - started > self._listen_timeout_s:
                    return None
                if in_speech and now - speech_started > self._max_utterance_s:
                    break
                try:
                    chunk = frames.get(timeout=0.5)
                except queue.Empty:
                    continue
                if len(chunk) != FRAME_SIZE:
                    continue

                event = vad(chunk, return_seconds=False)
                if event and "start" in event and not in_speech:
                    in_speech = True
                    speech_started = now
                    speech.extend(pre_roll)
                    if on_audio and pre_roll:
                        on_audio(to_pcm16(np.concatenate(pre_roll)))
                if in_speech:
                    speech.append(chunk)
                    if on_audio:
                        on_audio(to_pcm16(chunk))
                    if event and "end" in event:
                        break
                else:
                    pre_roll = (pre_roll + [chunk])[-self._pre_roll_frames:]
        finally:
            stream.stop()
            stream.close()
            vad.reset_states()

        samples = np.concatenate(speech) if speech else np.zeros(0, dtype="float32")
        if len(samples) / SAMPLE_RATE < self._min_speech_s:
            return None
        return to_wav_bytes(samples, SAMPLE_RATE)
