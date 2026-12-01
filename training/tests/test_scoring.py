from functiongemma import scoring

DEV = "Current date and time given in YYYY-MM-DDTHH:MM:SS format: 2026-11-27T10:00:00\nDay of week is Friday\nYou are a model"


def row(user, args, name="create_reminder"):
    return {"messages": [{"role": "developer", "content": DEV}, {"role": "user", "content": user},
                         {"role": "assistant", "tool_calls": [{"function": {"name": name, "arguments": args}}]}]}


def call(name, **args):
    from functiongemma import callparse
    return callparse.render_call(name, args) + "<end_of_turn>"


def test_row_now_read_from_developer_text():
    assert scoring.row_now(row("x", {})).isoformat() == "2026-11-27T10:00:00"


def test_raw_and_normalized_exact_are_reported_separately():
    r = row("remind me to call mum at 6pm tmrw", {"title": "Call mum", "time": "6pm", "date": "tmrw"})
    same = call("create_reminder", title="Call mum", time="6pm", date="tmrw")
    meaning = call("create_reminder", title="call  mum", time="18:00", date="tomorrow")
    wrong_time = call("create_reminder", title="Call mum", time="7pm", date="tmrw")
    invented = call("create_reminder", title="Call mum", time="6pm", date="tmrw", repeat_days=["mon"])
    res, fails = scoring.score([r, r, r, r], [same, meaning, wrong_time, invented])
    assert res["positives"] == 4
    assert res["exact_match"] == 0.25 and res["normalized_match"] == 0.5
    assert res["per_tool"]["create_reminder"]["normalized"] == 2
    assert any(f.get("note") == "normalized only" for f in fails)


def test_missing_time_is_not_the_same_as_invented_nine():
    r = row("remind me to buy milk", {"title": "Buy milk"})
    res, _ = scoring.score([r], [call("create_reminder", title="Buy milk", time="09:00")])
    assert res["normalized_match"] == 0.0


def test_date_is_read_against_the_rows_now():
    r = row("remind me on 20/4 at 9am", {"title": "X", "time": "9am", "date": "20/4"})
    res, _ = scoring.score([r], [call("create_reminder", title="X", time="9am", date="2027-04-20")])
    assert res["normalized_match"] == 1.0


def test_other_tools_and_negatives():
    on = row("torch on", {}, "turn_on_flashlight")
    neg = {"messages": [None, {"role": "user", "content": "hi"}, {"role": "assistant", "content": "hello"}]}
    res, _ = scoring.score([on, neg], [call("turn_on_flashlight"), call("turn_on_flashlight")])
    assert res["exact_match"] == 1.0 and res["false_trigger_rate"] == 1.0
