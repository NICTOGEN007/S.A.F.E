"""Tiny client for the local Ollama server (http://localhost:11434). Only used for data generation."""
from __future__ import annotations

import json
import subprocess
import time

import threading

import requests

from . import thermal

HOST = "http://localhost:11434"
PAUSE_S = 1.0            # breather between requests so the GPU is not pinned at 100% for an hour
NUM_THREAD = 4            # lower to 2 if the CPU still overshoots
_lock = threading.Lock()  # one request at a time, always
_thermal = thermal.Thermal("ollama", background=True)
DEFAULT_MODEL = "qwen2.5:7b"


def available(host: str = HOST) -> bool:
    try:
        return requests.get(f"{host}/api/tags", timeout=3).ok
    except requests.RequestException:
        return False


def chat(messages: list[dict], model: str = DEFAULT_MODEL, temperature: float = 0.8, num_predict: int = 512,
         json_mode: bool = False, host: str = HOST, timeout: int = 180, keep_alive: str = "10m",
         seed: int | None = None) -> str:
    # num_thread caps the server's CPU threads (heat); num_gpu 99 keeps every layer on the GPU
    opts = {"temperature": temperature, "num_predict": num_predict, "top_p": 0.95, "num_thread": NUM_THREAD, "num_gpu": 99}
    if seed is not None:
        opts["seed"] = seed
    body = {"model": model, "messages": messages, "stream": False, "options": opts, "keep_alive": keep_alive}
    if json_mode:
        body["format"] = "json"
    last = None
    with _lock:
        for attempt in range(3):
            _thermal.wait_if_hot(force=True)   # sleeps here while the GPU/CPU is hot
            try:
                r = requests.post(f"{host}/api/chat", json=body, timeout=timeout)
                r.raise_for_status()
                out = r.json()["message"]["content"]
                time.sleep(PAUSE_S)
                return out
            except (requests.RequestException, KeyError) as e:  # retry transient errors
                last = e
                time.sleep(2 * (attempt + 1))
    raise RuntimeError(f"Ollama call failed: {last}")


def chat_json(messages: list[dict], **kw):
    """Like chat() but parses the reply as JSON; returns None if it is not valid JSON."""
    text = chat(messages, json_mode=True, **kw)
    try:
        return json.loads(text)
    except json.JSONDecodeError:
        return None


def unload(model: str = DEFAULT_MODEL) -> None:
    """Free the model from VRAM (same as `ollama stop`). Does not touch Ollama's service config."""
    try:
        subprocess.run(["ollama", "stop", model], check=False, capture_output=True, timeout=30)
    except Exception:
        pass
