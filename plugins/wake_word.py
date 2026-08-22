"""Custom wake-word detection trained on your own voice.

Three-step workflow:
1. record_samples() — record yourself saying the wake word (positive), plus
   negative audio (silence, other words, background noise, TV, etc.).
2. train_wake_word_model() — trains a small CNN on log-mel spectrograms of
   your recordings, with augmentation to multiply the effective dataset.
3. listen_for_wake_word() — runs continuously, scanning incoming audio in
   short hops and firing a callback the moment the wake word is detected.

This is a single-speaker keyword spotter: trained only on your recordings,
expect it to work well for *your* voice in your usual environment, not for
arbitrary speakers/rooms. It's not a substitute for a production wake-word
engine (openWakeWord, Porcupine) if you need cross-speaker robustness — but
it directly does what you asked: trained on your own audio.

Detection latency is bounded by HOP_SECONDS (default 0.1s) plus model
inference (~1-2ms on CPU for this tiny network) — comfortably under a 0.2s
budget. Lower HOP_SECONDS for tighter latency at the cost of more CPU use.

Requires: pip install torch librosa soundfile sounddevice numpy
(torch is already a dependency if you're using silero-vad from
speech_to_text.py, so this shouldn't add much on top of that.)
"""

from __future__ import annotations

import os
import queue
import threading
import time
from contextlib import contextmanager
from pathlib import Path
from typing import Callable

import numpy as np

# --- Tunables ---
SAMPLE_RATE = 16000
CLIP_SECONDS = 1.2          # length of one training / detection window
N_MELS = 40                 # mel-spectrogram bands
HOP_SECONDS = 0.1           # how often inference runs while listening —
                             # the main knob for detection latency
DETECTION_THRESHOLD = 0.85  # model output probability to count as a hit
COOLDOWN_SECONDS = 1.5      # ignore further detections for this long after one fires


@contextmanager
def _suppress_alsa_errors():
    """Silence noisy ALSA/JACK stderr spam that PortAudio prints on Linux."""
    devnull = os.open(os.devnull, os.O_WRONLY)
    old_stderr = os.dup(2)
    os.dup2(devnull, 2)
    try:
        yield
    finally:
        os.dup2(old_stderr, 2)
        os.close(devnull)
        os.close(old_stderr)


def _extract_features(samples: np.ndarray) -> np.ndarray:
    """Convert CLIP_SECONDS of audio into a fixed-size log-mel spectrogram."""
    import librosa

    target_len = int(SAMPLE_RATE * CLIP_SECONDS)
    if len(samples) < target_len:
        samples = np.pad(samples, (0, target_len - len(samples)))
    else:
        samples = samples[-target_len:]

    mel = librosa.feature.melspectrogram(
        y=samples.astype("float32"),
        sr=SAMPLE_RATE,
        n_mels=N_MELS,
        n_fft=400,
        hop_length=160,
    )
    log_mel = librosa.power_to_db(mel, ref=1.0)
    return log_mel.astype("float32")  # shape: (N_MELS, time_frames)


def record_samples(
    label: str,
    count: int,
    output_dir: str = "wake_word_data",
    duration: float = CLIP_SECONDS,
) -> None:
    """Interactively record ``count`` clips of ``duration`` seconds each.

    ``label`` should be "positive" (you saying the wake word) or "negative"
    (silence, other words, background noise, TV, etc — aim for roughly 2x
    as many negative clips as positive). Press Enter before each recording;
    it then captures for ``duration`` seconds automatically.
    """
    import sounddevice as sd
    import soundfile as sf

    out_dir = Path(output_dir) / label
    out_dir.mkdir(parents=True, exist_ok=True)
    existing = len(list(out_dir.glob("*.wav")))

    for i in range(count):
        input(f"[{label}] Sample {i + 1}/{count} — press Enter, then speak...")
        with _suppress_alsa_errors():
            audio = sd.rec(
                int(duration * SAMPLE_RATE), samplerate=SAMPLE_RATE, channels=1
            )
            sd.wait()
        path = out_dir / f"{label}_{existing + i:04d}.wav"
        sf.write(str(path), audio, SAMPLE_RATE)
        print(f"  saved {path}")

    print(f"Done. {count} '{label}' samples saved to {out_dir}")


def _augment(samples: np.ndarray, rng: np.random.Generator) -> np.ndarray:
    """Return a randomly augmented copy of a raw audio clip."""
    out = samples.copy()
    shift = int(rng.uniform(-0.15, 0.15) * SAMPLE_RATE)
    out = np.roll(out, shift)
    out = out * rng.uniform(0.6, 1.3)
    noise_level = rng.uniform(0.0, 0.02)
    out = out + rng.normal(0, noise_level, size=out.shape).astype("float32")
    return np.clip(out, -1.0, 1.0).astype("float32")


def _load_dataset(data_dir: str, augment_factor: int = 8):
    import soundfile as sf

    rng = np.random.default_rng(0)
    features, labels = [], []

    for label, y in (("positive", 1), ("negative", 0)):
        folder = Path(data_dir) / label
        wav_files = sorted(folder.glob("*.wav"))
        if not wav_files:
            raise FileNotFoundError(
                f"No .wav files in {folder} — run record_samples('{label}', ...) first."
            )
        for wav_path in wav_files:
            samples, sr = sf.read(str(wav_path), dtype="float32")
            if samples.ndim > 1:
                samples = samples[:, 0]
            if sr != SAMPLE_RATE:
                import librosa

                samples = librosa.resample(samples, orig_sr=sr, target_sr=SAMPLE_RATE)

            versions = [samples] + [_augment(samples, rng) for _ in range(augment_factor)]
            for v in versions:
                features.append(_extract_features(v))
                labels.append(y)

    X = np.stack(features)  # (N, N_MELS, T)
    y = np.array(labels, dtype="float32")
    return X, y


def _build_model(n_mels: int, n_frames: int):
    """Build (and shape-materialize) the wake-word CNN."""
    import torch
    import torch.nn as nn

    class Net(nn.Module):
        def __init__(self):
            super().__init__()
            self.conv = nn.Sequential(
                nn.Conv2d(1, 16, 3, padding=1),
                nn.BatchNorm2d(16),
                nn.ReLU(),
                nn.MaxPool2d(2),
                nn.Conv2d(16, 32, 3, padding=1),
                nn.BatchNorm2d(32),
                nn.ReLU(),
                nn.MaxPool2d(2),
            )
            self.head = nn.Sequential(
                nn.Flatten(),
                nn.LazyLinear(32),
                nn.ReLU(),
                nn.Dropout(0.3),
                nn.Linear(32, 1),
            )

        def forward(self, x):
            return self.head(self.conv(x)).squeeze(-1)

    model = Net()
    with torch.no_grad():
        model(torch.zeros(1, 1, n_mels, n_frames))  # materialize LazyLinear
    return model


def train_wake_word_model(
    data_dir: str = "wake_word_data",
    model_out_path: str = "wake_word_model.pt",
    epochs: int = 30,
    augment_factor: int = 8,
) -> None:
    """Train a small CNN on your recorded samples and save it.

    Run record_samples("positive", ...) and record_samples("negative", ...)
    first. Aim for at least ~20 positive and ~40 negative real recordings —
    augmentation multiplies each into ``augment_factor`` extra variants, but
    it can't manufacture voice/word variety that isn't in your real samples.
    """
    import torch
    import torch.nn as nn
    from torch.utils.data import DataLoader, TensorDataset, random_split

    X, y = _load_dataset(data_dir, augment_factor=augment_factor)

    mean, std = float(X.mean()), float(X.std() + 1e-6)
    X = (X - mean) / std

    X_t = torch.from_numpy(X).unsqueeze(1)  # (N, 1, N_MELS, T)
    y_t = torch.from_numpy(y)

    dataset = TensorDataset(X_t, y_t)
    n_val = max(1, int(0.15 * len(dataset)))
    train_ds, val_ds = random_split(dataset, [len(dataset) - n_val, n_val])
    train_loader = DataLoader(train_ds, batch_size=16, shuffle=True)
    val_loader = DataLoader(val_ds, batch_size=16)

    model = _build_model(X.shape[1], X.shape[2])
    optimizer = torch.optim.Adam(model.parameters(), lr=1e-3)
    loss_fn = nn.BCEWithLogitsLoss()

    best_val_acc, best_state = 0.0, None

    for epoch in range(epochs):
        model.train()
        for xb, yb in train_loader:
            optimizer.zero_grad()
            loss = loss_fn(model(xb), yb)
            loss.backward()
            optimizer.step()

        model.eval()
        correct, total = 0, 0
        with torch.no_grad():
            for xb, yb in val_loader:
                preds = (torch.sigmoid(model(xb)) > 0.5).float()
                correct += (preds == yb).sum().item()
                total += yb.numel()
        val_acc = correct / max(total, 1)
        if val_acc >= best_val_acc:
            best_val_acc = val_acc
            best_state = {k: v.clone() for k, v in model.state_dict().items()}
        print(f"epoch {epoch + 1}/{epochs}  val_acc={val_acc:.3f}")

    model.load_state_dict(best_state)
    torch.save(
        {
            "state_dict": model.state_dict(),
            "input_shape": (X.shape[1], X.shape[2]),
            "mean": mean,
            "std": std,
        },
        model_out_path,
    )
    print(f"Saved model to {model_out_path} (best val_acc={best_val_acc:.3f})")

# Global variables to cache models so they don't reload every loop
_wake_word_model = None
_wake_word_mean = None
_wake_word_std = None

def listen_for_wake_word(
    on_detected: Callable[[], None],
    model_path: str = "wake_word_model.pt",
    device_index: int | None = None,
    threshold: float = DETECTION_THRESHOLD,
    cooldown_s: float = COOLDOWN_SECONDS,
) -> Callable[[], None]:
    global _wake_word_model, _wake_word_mean, _wake_word_std
    import sounddevice as sd
    import torch

    if _wake_word_model is None:
        print("  -> [WakeWord] Loading Wake Word model into RAM...")
        checkpoint = torch.load(model_path, map_location="cpu", weights_only=False)
        _wake_word_model = _build_model(*checkpoint["input_shape"])
        _wake_word_model.load_state_dict(checkpoint["state_dict"])
        _wake_word_model.eval()
        _wake_word_mean = checkpoint["mean"]
        _wake_word_std = checkpoint["std"]

    window_len = int(SAMPLE_RATE * CLIP_SECONDS)
    hop_len = int(SAMPLE_RATE * HOP_SECONDS)

    audio_queue: "queue.Queue[np.ndarray]" = queue.Queue()
    stop_event = threading.Event()

    def _callback(indata, frames, time_info, status) -> None:
        audio_queue.put(indata[:, 0].copy())

    def _worker() -> None:
        ring = np.zeros(window_len, dtype="float32")
        last_trigger = 0.0

        try:
            with _suppress_alsa_errors():
                stream = sd.InputStream(
                    samplerate=SAMPLE_RATE,
                    channels=1,
                    dtype="float32",
                    blocksize=hop_len,
                    device=device_index,
                    callback=_callback,
                )
                stream.start()
        except Exception as e:
            print(f"\n[FATAL MIC ERROR - WAKE WORD] OS refused to open microphone: {e}\n")
            return

        try:
            while not stop_event.is_set():
                try:
                    chunk = audio_queue.get(timeout=0.5)
                except queue.Empty:
                    continue

                ring = np.concatenate([ring, chunk])[-window_len:]

                feats = _extract_features(ring)
                feats = (feats - _wake_word_mean) / _wake_word_std
                x = torch.from_numpy(feats).unsqueeze(0).unsqueeze(0)
                with torch.no_grad():
                    prob = torch.sigmoid(_wake_word_model(x)).item()

                now = time.monotonic()
                if prob >= threshold and (now - last_trigger) > cooldown_s:
                    last_trigger = now
                    on_detected()
        finally:
            stream.stop()
            stream.close()

    thread = threading.Thread(target=_worker, daemon=True)
    thread.start()

    def stop() -> None:
        stop_event.set()
        thread.join(timeout=3)

    return stop

if __name__ == "__main__":
    import sys

    if len(sys.argv) < 2:
        print("Usage:")
        print("  python wake_word.py record positive 25")
        print("  python wake_word.py record negative 50")
        print("  python wake_word.py train")
        print("  python wake_word.py listen")
        sys.exit(0)

    command = sys.argv[1]

    if command == "record":
        record_samples(sys.argv[2], int(sys.argv[3]))

    elif command == "train":
        train_wake_word_model()

    elif command == "listen":
        def _on_detected() -> None:
            print("Wake word detected!")

        stop = listen_for_wake_word(_on_detected)
        print("Listening for wake word... press Ctrl+C to stop.")
        try:
            while True:
                time.sleep(0.2)
        except KeyboardInterrupt:
            stop()
            print("Stopped.")

    else:
        print(f"Unknown command: {command!r}")
        print("Usage:")
        print("  python wake_word.py record positive 25")
        print("  python wake_word.py record negative 50")
        print("  python wake_word.py train")
        print("  python wake_word.py listen")
        sys.exit(1)