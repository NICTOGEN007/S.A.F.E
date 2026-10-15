"""Prints the text instead of speaking it."""

from __future__ import annotations


class PrintVoice:
    def speak(self, text: str) -> None:
        print(f"[Voice] {text}")
