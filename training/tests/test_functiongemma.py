import json
import random
import re
from datetime import datetime

import pytest

from common import kt_prompts
from common.tools import load_tools, tool_names, params_of
from functiongemma import callparse, phrases, templates
from functiongemma.templates import create_reminder as R
from functiongemma.templates._base import Ctx, expand, expand_all


def test_tools_json_loaded_as_written():
    tools = load_tools()
    for t in tools:  # types stay lowercase: never converted
        assert t["parameters"]["type"] == "object"
        for p in params_of(t).values():
            assert p["type"] == p["type"].lower()


def test_every_tool_has_a_template():
    names = tool_names(load_tools())
    assert templates.missing(names) == [], f"add functiongemma/templates/<tool>.py for {templates.missing(names)}"
    mods = templates.load(names)
    for n, m in mods.items():
        assert callable(m.generate)


def test_missing_template_fails_loudly():
    with pytest.raises(RuntimeError, match="No phrase template"):
        templates.load(["create_reminder", "made_up_tool"])


def test_every_template_generates_valid_labels():
    tools = {t["name"]: t for t in load_tools()}
    mods = templates.load(list(tools))
    rng = random.Random(3)
    for name, mod in mods.items():
        props = params_of(tools[name])
        required = tools[name]["parameters"].get("required", [])
        for split in ("train", "eval"):
            for _ in range(60):
                ex = mod.generate(Ctx(rng, split, datetime(2026, 11, 27, 9, 0)))
                assert ex.tool == name and ex.user.strip()
                assert set(ex.args) <= set(props), (name, ex.args)
                assert set(required) <= set(ex.args), (name, ex.args)
                for k, v in ex.args.items():
                    enum = props[k].get("enum")
                    if enum:
                        assert v in enum
                    if props[k]["type"] == "array":
                        assert set(v) <= set(props[k]["items"].get("enum", v))


def test_reminder_labels_match_sentences():
    """The label comes from code and the sentence is rendered from the same values; the paraphrase validator (which
    only looks at the sentence) must agree with the label for nearly all generated rows."""
    rng = random.Random(4)
    bad = []
    n = 800
    for i in range(n):
        ex = R.generate(Ctx(rng, "train" if i % 2 else "eval", datetime(2026, 11, 27, 9, 0, 0)))
        if not R.validate_paraphrase(ex.user, ex.args):
            bad.append((ex.user, ex.args))
    assert len(bad) / n < 0.04, bad[:8]


NOW = datetime(2026, 11, 27, 9, 0)


def _reminders(n, seed, split="train"):
    rng = random.Random(seed)
    return [R.generate(Ctx(rng, split if split != "mixed" else ("train" if i % 2 else "eval"), NOW)) for i in range(n)]


def test_reminder_values_are_copied_as_said():
    """time, date and title appear word for word (case aside) in the sentence; nothing is converted."""
    for ex in _reminders(1500, 5, "mixed"):
        low = " ".join(ex.user.lower().split())
        for k in ("time", "date", "title"):
            if k in ex.args:
                assert " ".join(ex.args[k].lower().split()) in low, (k, ex.user, ex.args)
        assert not ex.args["title"].lower().startswith(("about ", "to "))


def test_reminder_phrases_are_readable_by_the_app_reader():
    """Every phrase the generator writes is one the (Python port of the) app normalizer understands, and for unambiguous
    wordings it reads back to the very time / day the generator picked."""
    for ex in _reminders(3000, 6, "mixed"):
        a = ex.args
        if "time" in a:
            t = phrases.normalize_time(a["time"])
            assert t is not None, (ex.user, a)
            if "time" in ex.truth:
                assert t == ex.truth["time"], (ex.user, a, t)
        if "date" in a:
            d = phrases.normalize_date(a["date"], NOW, a.get("time"))
            assert d is not None, (ex.user, a)
            if "date" in ex.truth:
                assert d == ex.truth["date"], (ex.user, a, d)


def test_reminder_variety():
    exs = _reminders(3000, 7, "mixed")
    n = len(exs)
    assert sum("time" not in e.args for e in exs) > 0.10 * n          # no time said
    assert sum("date" not in e.args and "repeat_days" not in e.args for e in exs) > 0.10 * n   # no day said
    assert sum("time" not in e.args and "date" not in e.args and "repeat_days" not in e.args for e in exs) > 0.01 * n  # neither
    assert sum("repeat_days" in e.args for e in exs) > 0.15 * n
    reps = {tuple(e.args["repeat_days"]) for e in exs if "repeat_days" in e.args}
    assert ("mon", "tue", "wed", "thu", "fri") in reps and ("sat", "sun") in reps and len(reps) > 15
    times = [e.args["time"].lower() for e in exs if "time" in e.args]
    for needle in ("half past", "quarter", "noon", "in the evening", "o'clock"):
        assert any(needle in t for t in times), needle
    assert any(re.fullmatch(r"\d{1,2}\.\d\d ?(am|pm)", t) for t in times), "8.55pm style"
    assert any(re.fullmatch(r"\d\d\.\d\d", t) for t in times), "20.35 style"
    dates = [e.args["date"].lower() for e in exs if "date" in e.args]
    assert any(re.fullmatch(r"\d{1,2}/\d{1,2}", d) for d in dates), "20/4 style"
    assert any(d.startswith("next ") for d in dates) and any(re.search(r"\d(st|nd|rd|th) of ", d) for d in dates)


def test_known_time_conversions_via_labels():
    # the validator accepts rewordings that keep the as-said words and rejects ones that lose or change them
    args = {"title": "Call mum", "time": "6pm", "date": "tomorrow"}
    assert R.validate_paraphrase("call mum tomorrow at 6pm, remind me", args)
    assert R.validate_paraphrase("Tomorrow 6PM ring mum pls", {**args, "title": "Call mum"}) is False  # 'ring' != 'call'
    assert not R.validate_paraphrase("call mum tomorrow at 7pm", args)
    assert not R.validate_paraphrase("call mum tomorrow at 18:00", args)    # same time, but not as said
    assert not R.validate_paraphrase("call mum at 6pm", args)              # day lost
    assert not R.validate_paraphrase("call mum friday at 6pm", args)       # wrong day
    assert not R.validate_paraphrase("remind me tomorrow at 6pm", args)    # task lost


def test_validator_repeat_and_explicit_dates():
    a = {"title": "Take vitamins", "time": "7:30 am", "repeat_days": ["mon", "thu"]}
    assert R.validate_paraphrase("every monday and thursday at 7:30 am take vitamins", a)
    assert not R.validate_paraphrase("every monday at 7:30 am take vitamins", a)
    assert not R.validate_paraphrase("take vitamins tomorrow 7:30 am", a)
    d = {"title": "Buy a gift", "time": "9 am", "date": "25th december"}
    assert R.validate_paraphrase("buy a gift on 25th december at 9 am", d)
    assert not R.validate_paraphrase("remind me 25 dec 9am to buy a gift", d)      # reworded date: not as said
    assert not R.validate_paraphrase("buy a gift on 26th december at 9 am", d)
    daily = {"title": "Drink water", "time": "10am", "repeat_days": ["mon", "tue", "wed", "thu", "fri", "sat", "sun"]}
    assert R.validate_paraphrase("drink water daily at 10am", daily)
    wk = {"title": "Go to the gym", "time": "6am", "repeat_days": ["mon", "tue", "wed", "thu", "fri"]}
    assert R.validate_paraphrase("gym on weekdays 6am, go to the gym", wk)


def test_validator_rejects_invented_time_or_day():
    a = {"title": "Call mum"}
    assert R.validate_paraphrase("remind me to call mum", a)
    assert not R.validate_paraphrase("remind me to call mum at 6 pm", a)
    assert not R.validate_paraphrase("remind me to call mum tomorrow", a)
    assert not R.validate_paraphrase("remind me on 20/4 to call mum", a)
    t = {"title": "Call mum", "time": "6pm"}
    assert R.validate_paraphrase("remind me to call mum at 6pm", t)
    assert not R.validate_paraphrase("remind me to call mum at 6pm tomorrow", t)


def test_gen_data_drops_rows_whose_values_are_not_as_said():
    from functiongemma import gen_data
    mods = templates.load(tool_names(load_tools()))
    ok = {"meta": {"tool": "create_reminder"}, "messages": [None, {"content": "remind me at half past 10 to call mum"},
          {"tool_calls": [{"function": {"name": "create_reminder", "arguments": {"title": "Call mum", "time": "Half Past 10"}}}]}]}
    bad = {"meta": {"tool": "create_reminder"}, "messages": [None, {"content": "remind me at 10:30 to call mum"},
           {"tool_calls": [{"function": {"name": "create_reminder", "arguments": {"title": "Call mum", "time": "half past 10"}}}]}]}
    other = {"meta": {"tool": None}, "messages": [None, {"content": "hi"}, {"content": "-"}]}
    kept, dropped = gen_data.drop_unsaid(mods, [ok, bad, other])
    assert kept == [ok, other] and dropped == 1
    assert not gen_data.asaid_ok(mods, "create_reminder", "remind me tomorrow", {"title": "x", "date": "tmrw"})


def test_news_phrases_do_not_overlap():
    from functiongemma.templates import open_news, refresh_news
    o = set(expand_all(open_news.NO_TOPIC)) | {t.replace("{T}", "tech") for t in expand_all(open_news.WITH_TOPIC)}
    r = set(refresh_news.PHRASES)
    assert not (o & r)
    assert not [x for x in o if re.search(r"\b(refresh|reload|update|fetch|sync)\b", x)], "open_news must not use refresh verbs"
    assert not [x for x in r if re.search(r"\b(show|open|pull up|bring up|read)\b", x)], "refresh_news must not use viewing verbs"


def test_expand_alternation():
    assert sorted(expand("{a|b} x {c|}")) == ["a x", "a x c", "b x", "b x c"]


def test_callparse_roundtrip():
    for name, args in [("create_reminder", {"title": "Call mum", "time": "6pm", "date": "tomorrow"}),
                       ("create_reminder", {"title": "Take vitamins", "time": "half past 7", "repeat_days": ["mon", "thu"]}),
                       ("turn_on_flashlight", {}), ("open_news", {"topic": "tech"})]:
        text = callparse.render_call(name, args) + "<end_of_turn>"
        assert callparse.parse_calls(text) == [{"name": name, "arguments": args}]


def test_callparse_matches_documented_format():
    s = "<start_function_call>call:create_reminder{title:<escape>Call mum<escape>,time:<escape>18:00<escape>,date:<escape>tomorrow<escape>}<end_function_call>"
    assert callparse.parse_calls(s)[0]["arguments"] == {"title": "Call mum", "time": "18:00", "date": "tomorrow"}
    s = "<start_function_call>call:create_reminder{title:<escape>Take vitamins<escape>,time:<escape>07:30<escape>,repeat_days:[<escape>mon<escape>,<escape>thu<escape>]}<end_function_call>"
    assert callparse.parse_calls(s)[0]["arguments"]["repeat_days"] == ["mon", "thu"]
    assert callparse.parse_text("Sorry, I can't do that.<end_of_turn>") == "Sorry, I can't do that."
    assert callparse.parse_text(s) is None
    assert callparse.parse_calls("<start_function_call>garbage<end_function_call>") == []


def test_developer_text_matches_app_exactly():
    now = datetime(2026, 3, 4, 7, 8, 9)
    assert kt_prompts.action_system(now) == (
        "Current date and time given in YYYY-MM-DDTHH:MM:SS format: 2026-03-04T07:08:09\n"
        "Day of week is Wednesday\n"
        "You are a model that can do function calling with the following functions")


def test_java_format():
    dt = datetime(2026, 11, 27, 15, 5, 9)
    assert kt_prompts.java_format("yyyy-MM-dd'T'HH:mm:ss", dt) == "2026-11-27T15:05:09"
    assert kt_prompts.java_format("EEEE d MMMM yyyy, h:mm a", dt) == "Friday 27 November 2026, 3:05 PM"


def test_dataset_rows_follow_google_layout(tmp_path):
    from functiongemma import gen_data
    tools = load_tools()
    mods = templates.load(tool_names(tools))
    rows = gen_data.generate_split(tools, mods, "train", 120, 0.2, random.Random(1), set())
    assert len(rows) == 120
    neg = [r for r in rows if r["meta"]["tool"] is None]
    assert 15 <= len(neg) <= 33
    for r in rows:
        roles = [m["role"] for m in r["messages"]]
        assert roles == ["developer", "user", "assistant"]
        assert r["messages"][0]["content"].startswith("Current date and time given in YYYY-MM-DDTHH:MM:SS format: ")
        a = r["messages"][2]
        assert ("tool_calls" in a) != ("content" in a)
    json.dumps(rows)
