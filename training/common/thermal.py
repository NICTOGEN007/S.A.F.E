"""Keeps the laptop from getting too hot. Used by every long job: training callbacks, the Ollama client, conversion.

Pause when the GPU reaches 80 C or the CPU package reaches 85 C; resume only at GPU <= 70 C and CPU <= 75 C.
Temperatures are polled every 1 s by a background sampler. The GPU is judged on its latest reading; the CPU on its
average over the last CPU_WINDOW_S seconds (default 5, env THERMAL_CPU_WINDOW; 0 = instant), because a laptop CPU package
jumps to ~95 C for a second whenever one thread boosts and drops straight back: only sustained heat should pause a job.
After a pause it stays paused at least 10 s and until cool. Every pause and resume is logged with its temperatures, and per-phase counts and
peaks are appended to training/out/thermal_stats.jsonl (phase name from the THERMAL_PHASE environment variable or the
`phase` argument). The GPU power limit cannot be set without sudo, so this only ever sleeps / stops work.

Command line:
    python -m common.thermal now                      # print current temperatures
    python -m common.thermal guard --pgid N           # SIGSTOP the process group when hot, SIGCONT when cool; exits when it ends
    python -m common.thermal summary                  # pauses and peaks per phase, from thermal_stats.jsonl
"""
from __future__ import annotations

import argparse
import atexit
import glob
import json
import os
import signal
import subprocess
import sys
import threading
import time
from collections import deque
from pathlib import Path

GPU_PAUSE, CPU_PAUSE = 80.0, 85.0
GPU_RESUME, CPU_RESUME = 70.0, 75.0
if os.environ.get("THERMAL_TEST_LIMITS"):  # "gpu_pause,cpu_pause,gpu_resume,cpu_resume": only for testing the guard
    GPU_PAUSE, CPU_PAUSE, GPU_RESUME, CPU_RESUME = (float(x) for x in os.environ["THERMAL_TEST_LIMITS"].split(","))
POLL_S = 1.0           # sensors are read every second
MIN_HOLD_S = 10.0      # after a pause, stay paused at least this long (no flapping)
_real_sleep = time.sleep  # the sampler thread keeps real time even if a test patches time.sleep
CPU_WINDOW_S = float(os.environ.get("THERMAL_CPU_WINDOW", "5"))  # CPU judged on its average over this many seconds
STATS = Path(__file__).resolve().parents[1] / "out" / "thermal_stats.jsonl"


def gpu_temp() -> float | None:
    try:
        out = subprocess.run(["nvidia-smi", "--query-gpu=temperature.gpu", "--format=csv,noheader"],
                             capture_output=True, text=True, timeout=10).stdout.strip().splitlines()
        return max(float(x) for x in out) if out else None
    except Exception:
        return None


def _pkg_zone() -> str | None:
    for z in sorted(glob.glob("/sys/class/thermal/thermal_zone*")):
        try:
            if Path(z, "type").read_text().strip() == "x86_pkg_temp":
                return z + "/temp"
        except OSError:
            pass
    return None


def cpu_temp() -> float | None:
    p = _pkg_zone()
    if p:
        try:
            return int(Path(p).read_text().strip()) / 1000.0
        except (OSError, ValueError):
            pass
    try:  # fallback: coretemp via sensors
        out = subprocess.run(["sensors", "-u"], capture_output=True, text=True, timeout=10).stdout
        vals = [float(l.split(":")[1]) for l in out.splitlines() if "temp1_input" in l]
        return max(vals) if vals else None
    except Exception:
        return None


def temps() -> tuple[float | None, float | None]:
    return gpu_temp(), cpu_temp()


def cpu_average(samples, now: float, window: float = CPU_WINDOW_S) -> float | None:
    """Mean CPU temperature of the (time, cpu) samples within `window` seconds of `now`; the latest one if window <= 0."""
    vals = [c for t, c in samples if c is not None and (window <= 0 or now - t <= window)]
    if not vals:
        return None
    return vals[-1] if window <= 0 else sum(vals) / len(vals)


def is_hot(g, c) -> bool:
    return (g is not None and g >= GPU_PAUSE) or (c is not None and c >= CPU_PAUSE)


def is_cool(g, c) -> bool:
    return (g is None or g <= GPU_RESUME) and (c is None or c <= CPU_RESUME)


def _fmt(g, c) -> str:
    avg = f" ({CPU_WINDOW_S:.0f}s avg)" if CPU_WINDOW_S > 0 else ""
    return f"GPU {g if g is None else round(g)}C CPU {c if c is None else round(c)}C{avg}"


class Thermal:
    """One per process. `wait_if_hot()` blocks while too hot. Cheap to call often: it only reads the sensors every POLL_S."""

    def __init__(self, phase: str | None = None, log=print, background: bool = False):
        self.phase = phase or os.environ.get("THERMAL_PHASE", "unnamed")
        self.log = log
        self.pauses = 0
        self.paused_s = 0.0
        self.peak_gpu = 0.0
        self.peak_cpu = 0.0
        self._last = 0.0
        self._last_hot = False
        self._cpu = deque(maxlen=120)   # (monotonic time, cpu C), one per second
        self._gpu: float | None = None
        self._lock = threading.Lock()
        self._sampler: threading.Thread | None = None
        # background=True: a 1 s sampler thread, for callers that only check now and then (a training step is ~8 s).
        # background=False: read the sensors on each call, for callers that already loop every second (the guard).
        self._background = background
        atexit.register(self.save)

    def _read(self):
        g, c = temps()
        with self._lock:
            if g is not None:
                self.peak_gpu = max(self.peak_gpu, g)   # peaks stay raw readings
            if c is not None:
                self.peak_cpu = max(self.peak_cpu, c)
            self._gpu = g
            self._cpu.append((time.monotonic(), c))

    def _run_sampler(self):
        while True:
            self._read()
            _real_sleep(POLL_S)

    def _sample(self):
        """(latest GPU, CPU averaged over CPU_WINDOW_S). Starts the 1 s background sampler on first use, so the average
        is real even when the caller (e.g. a training step of ~8 s) only asks now and then."""
        if not self._background:
            self._read()
        elif self._sampler is None:
            self._read()
            self._sampler = threading.Thread(target=self._run_sampler, daemon=True)
            self._sampler.start()
        with self._lock:
            return self._gpu, cpu_average(list(self._cpu), time.monotonic())

    def wait_if_hot(self, force: bool = False) -> bool:
        """Returns True if it had to pause."""
        now = time.monotonic()
        if not force and now - self._last < POLL_S:
            return False
        self._last = now
        g, c = self._sample()
        if not is_hot(g, c):
            return False
        self.pauses += 1
        t0 = time.monotonic()
        self.log(f"[thermal:{self.phase}] PAUSE at {_fmt(g, c)} (limit GPU {GPU_PAUSE:.0f} / CPU {CPU_PAUSE:.0f}); "
                 f"resuming at GPU <= {GPU_RESUME:.0f} and CPU <= {CPU_RESUME:.0f}")
        while True:
            time.sleep(POLL_S)
            g, c = self._sample()
            if is_cool(g, c) and time.monotonic() - t0 >= MIN_HOLD_S:
                break
        dt = time.monotonic() - t0
        self.paused_s += dt
        self.log(f"[thermal:{self.phase}] RESUME at {_fmt(g, c)} after {dt:.0f}s")
        self._last = time.monotonic()
        return True

    def stats(self) -> dict:
        return {"phase": self.phase, "pauses": self.pauses, "paused_s": round(self.paused_s),
                "peak_gpu": self.peak_gpu, "peak_cpu": self.peak_cpu, "time": time.strftime("%F %T")}

    def save(self):
        if not (self.peak_gpu or self.peak_cpu):
            return  # never sampled: nothing to report
        try:
            STATS.parent.mkdir(parents=True, exist_ok=True)
            with STATS.open("a") as f:
                f.write(json.dumps(self.stats()) + "\n")
        except OSError:
            pass


_default: Thermal | None = None


def default(phase: str | None = None) -> Thermal:
    global _default
    if _default is None:
        _default = Thermal(phase, background=True)
    return _default


def limit_threads(n: int = 8) -> None:
    """Moderate CPU use: at most n torch/BLAS threads."""
    for k in ("OMP_NUM_THREADS", "MKL_NUM_THREADS", "OPENBLAS_NUM_THREADS"):
        os.environ.setdefault(k, str(n))
    try:
        import torch
        torch.set_num_threads(n)
    except ImportError:
        pass


try:  # the training callback needs transformers; the rest of this module does not
    from transformers import TrainerCallback

    class ThermalCallback(TrainerCallback):
        """Checks temperatures about every 5 s during training and sleeps until cool."""

        def __init__(self, phase: str | None = None):
            self.t = Thermal(phase, background=True)

        def on_step_end(self, args, state, control, **kw):
            self.t.wait_if_hot()

        def on_prediction_step(self, args, state, control, **kw):
            self.t.wait_if_hot()
except ImportError:  # pragma: no cover
    ThermalCallback = None  # type: ignore


# ------------------------------------------------------------------ guard for external processes
def _group_alive(pgid: int) -> bool:
    try:
        os.killpg(pgid, 0)
        return True
    except ProcessLookupError:
        return False
    except PermissionError:
        return True


def guard(pgid: int, phase: str) -> int:
    """SIGSTOP the whole process group when hot, SIGCONT when cool. Always SIGCONT on the way out."""
    t = Thermal(phase)
    stopped = False

    def cont(*_):
        try:
            os.killpg(pgid, signal.SIGCONT)
        except (ProcessLookupError, PermissionError):
            pass

    def bye(*_):
        cont()
        t.save()
        os._exit(0)

    signal.signal(signal.SIGTERM, bye)
    signal.signal(signal.SIGINT, bye)
    try:
        t0 = 0.0
        while _group_alive(pgid):
            g, c = t._sample()
            if not stopped and is_hot(g, c):
                stopped = True
                t.pauses += 1
                t0 = time.monotonic()
                os.killpg(pgid, signal.SIGSTOP)
                print(f"[thermal:{phase}] STOP job at {_fmt(g, c)}", flush=True)
            elif stopped and is_cool(g, c) and time.monotonic() - t0 >= MIN_HOLD_S:
                stopped = False
                t.paused_s += time.monotonic() - t0
                os.killpg(pgid, signal.SIGCONT)
                print(f"[thermal:{phase}] CONTINUE job at {_fmt(g, c)}", flush=True)
            time.sleep(POLL_S)
    finally:
        cont()
        t.save()
    return 0


def summary() -> None:
    if not STATS.exists():
        print("no thermal stats yet")
        return
    agg: dict[str, dict] = {}
    for line in STATS.read_text().splitlines():
        try:
            d = json.loads(line)
        except json.JSONDecodeError:
            continue
        a = agg.setdefault(d["phase"], {"pauses": 0, "paused_s": 0, "peak_gpu": 0, "peak_cpu": 0})
        a["pauses"] += d["pauses"]
        a["paused_s"] += d["paused_s"]
        a["peak_gpu"] = max(a["peak_gpu"], d["peak_gpu"])
        a["peak_cpu"] = max(a["peak_cpu"], d["peak_cpu"])
    for p, a in agg.items():
        print(f"{p:28s} pauses={a['pauses']:3d} paused={a['paused_s']:5d}s peak GPU={a['peak_gpu']:.0f}C peak CPU={a['peak_cpu']:.0f}C")


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    sub.add_parser("now")
    sub.add_parser("summary")
    g = sub.add_parser("guard")
    g.add_argument("--pgid", type=int, required=True)
    g.add_argument("--phase", default=os.environ.get("THERMAL_PHASE", "job"))
    a = ap.parse_args()
    if a.cmd == "now":
        print(_fmt(*temps()))
    elif a.cmd == "summary":
        summary()
    else:
        sys.exit(guard(a.pgid, a.phase))
