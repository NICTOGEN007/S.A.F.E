"""Your own wake word, trained on your voice with plugins/wake_word.py."""

from __future__ import annotations

from typing import Callable


class CustomCNNWakeWord:
    def __init__(
        self,
        model_path: str = "wake_word_model.pt",
        threshold: float = 0.85,
        cooldown_s: float = 1.5,
        device: int | None = None,
    ) -> None:
        self._options = dict(model_path=model_path, threshold=threshold, cooldown_s=cooldown_s, device_index=device)
        self._stop: Callable[[], None] | None = None

    def start(self, on_detected: Callable[[], None]) -> None:
        from plugins.wake_word import listen_for_wake_word

        self.stop()
        self._stop = listen_for_wake_word(on_detected, **self._options)

    def stop(self) -> None:
        if self._stop is not None:
            self._stop()
            self._stop = None
