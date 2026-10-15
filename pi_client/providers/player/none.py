"""Prints instead of playing sound. For testing without a speaker."""

from __future__ import annotations


class NoPlayer:
    def play_wav(self, wav: bytes) -> None:
        print(f"[Player] (would play {len(wav)} bytes of audio)")

    def play_cue(self, name: str) -> None:
        print(f"[Player] *{name} cue*")

    def stop(self) -> None:
        print("[Player] (stopped)")
