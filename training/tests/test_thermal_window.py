from common.thermal import cpu_average


def test_short_spike_is_averaged_out():
    # one second at 95 C among cool readings: the 5 s average stays well under the 85 C pause line
    samples = [(0, 55.0), (1, 56.0), (2, 95.0), (3, 57.0), (4, 55.0)]
    assert cpu_average(samples, now=4, window=5) < 85


def test_sustained_heat_still_pauses():
    samples = [(t, 90.0) for t in range(6)]
    assert cpu_average(samples, now=5, window=5) >= 85


def test_old_samples_fall_out_of_the_window():
    samples = [(0, 99.0), (10, 60.0), (11, 61.0)]
    assert cpu_average(samples, now=11, window=5) == 60.5


def test_window_zero_means_instant():
    samples = [(0, 50.0), (1, 95.0)]
    assert cpu_average(samples, now=1, window=0) == 95.0


def test_no_readings():
    assert cpu_average([(0, None)], now=0) is None
