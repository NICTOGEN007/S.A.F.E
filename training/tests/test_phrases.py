"""The Python phrase reader must agree with the app's. Both read android/app/src/test/resources/ai/phrases.json."""
import json
from datetime import datetime
from pathlib import Path

import pytest

from functiongemma import phrases as P

FIXTURE = Path(__file__).resolve().parents[2] / "android" / "app" / "src" / "test" / "resources" / "ai" / "phrases.json"
FX = json.loads(FIXTURE.read_text(encoding="utf-8"))
NOW = datetime.fromisoformat(FX["dateNow"])


@pytest.mark.parametrize("row", FX["times"], ids=lambda r: repr(r["phrase"]))
def test_time_phrase_matches_fixture(row):
    assert P.normalize_time(row["phrase"]) == row["expect"]


@pytest.mark.parametrize("row", FX["dates"], ids=lambda r: repr(r["phrase"]))
def test_date_phrase_matches_fixture(row):
    d = P.resolve_date(row["phrase"], row.get("minute", FX["defaultMinute"]), NOW)
    assert (d.isoformat() if d else None) == row["expect"]


def test_fixture_is_big_enough():
    assert len(FX["times"]) > 50 and len(FX["dates"]) > 50


def test_normalize_helpers():
    assert P.normalize_time(None) is None and P.normalize_time("") is None
    assert P.normalize_time("6pm") == P.normalize_time("18:00") == "18:00"
    assert P.normalize_date("tomorrow", NOW) == "2026-11-28"
    assert P.normalize_date(None, NOW) is None
    # a reminder on "friday" said at 10:00 on a Friday: 6pm is still today, 9am (already passed) is next week
    assert P.normalize_date("friday", NOW, "6pm") == "2026-11-27"
    assert P.normalize_date("friday", NOW, "9am") == "2026-12-04"
    assert P.normalize_date("friday", NOW) == "2026-12-04"  # no time: 09:00, already passed today
