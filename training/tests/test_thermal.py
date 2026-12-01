from common import thermal as T


def test_thresholds(monkeypatch):
    assert T.is_hot(80, 50) and T.is_hot(50, 85) and not T.is_hot(79, 84)
    assert T.is_cool(70, 75) and not T.is_cool(71, 70) and not T.is_cool(60, 76)
    assert T.is_cool(None, None) and not T.is_hot(None, None)


def test_pause_and_resume(monkeypatch):
    clock = [1000.0]
    temps = iter([(85, 60), (75, 70), (68, 70)] + [(60, 60)] * 50)
    logs = []
    monkeypatch.setattr(T, "temps", lambda: next(temps))
    monkeypatch.setattr(T.time, "sleep", lambda s: clock.__setitem__(0, clock[0] + s))
    monkeypatch.setattr(T.time, "monotonic", lambda: clock[0])
    t = T.Thermal("test", log=logs.append)
    assert t.wait_if_hot(force=True) is True
    assert t.pauses == 1 and any("PAUSE" in l for l in logs) and any("RESUME" in l for l in logs)
    assert t.peak_gpu == 85
    assert t.paused_s >= T.MIN_HOLD_S          # never resumes before the minimum hold, even when already cool


def test_real_sensors_readable():
    g, c = T.temps()
    assert g is None or 10 < g < 110
    assert c is None or 10 < c < 120
