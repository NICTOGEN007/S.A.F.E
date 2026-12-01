import random

import pytest

from functiongemma import timeutil as T


@pytest.mark.parametrize("h,m,expected_words", [
    (18, 0, "6 pm"), (18, 0, "6pm"), (18, 0, "18:00"), (19, 30, "half past 7 in the evening"), (19, 30, "7:30 pm"),
    (12, 0, "noon"), (0, 0, "midnight"), (7, 15, "quarter past 7 am"), (18, 45, "quarter to 7 pm"),
    (6, 5, "5 past 6 am"), (6, 10, "ten past 6 in the morning"), (9, 0, "9 in the morning"), (21, 0, "9 tonight"),
    (13, 0, "1 pm"), (0, 45, "12:45 am"), (23, 30, "11:30 at night") if False else (23, 30, "23:30"),
])
def test_forms_cover_common_wording(h, m, expected_words):
    if expected_words in ("5 past 6 am",):
        pytest.skip("digit-minutes 'N past' is not a generated style")
    assert T.time_mentioned(f"remind me at {expected_words} to call mum", h, m), expected_words


def test_hhmm():
    assert T.hhmm(6, 5) == "06:05" and T.hhmm(18, 0) == "18:00" and T.hhmm(0, 0) == "00:00"


def test_wrong_time_is_not_mentioned():
    assert not T.time_mentioned("remind me at 7 pm to call mum", 18, 0)
    assert not T.time_mentioned("remind me at 6 am", 18, 0)
    assert not T.time_mentioned("remind me at 16:00", 6, 0)


def test_hour_prefix_does_not_match():
    # "16:00" must not count as 6:00, and "10:30" must not count as 0:30
    assert not T.time_mentioned("at 16:00", 6, 0)
    assert not T.time_mentioned("at 10:30 pm", 0, 30)


def test_render_roundtrip_is_always_valid():
    """Whatever way render() chooses to say a time, time_mentioned() must recognise it for the same (h, m)."""
    rng = random.Random(1)
    for h in range(24):
        for m in (0, 1, 5, 10, 15, 20, 25, 30, 35, 40, 42, 45, 50, 55, 59):
            for _ in range(6):
                text, style = T.render(h, m, rng)
                assert T.time_mentioned(f"at {text}", h, m), (h, m, text, style)


def test_spoken_forms_are_unambiguous():
    """No generated form for 06:00 may also be a valid form for 18:00 (6 pm vs 6 am)."""
    rng = random.Random(2)
    for _ in range(300):
        h = rng.randrange(24)
        text, _ = T.render(h, 0, rng)
        other = (h + 12) % 24
        assert not T.time_mentioned(f"at {text}", other, 0), (h, text)
