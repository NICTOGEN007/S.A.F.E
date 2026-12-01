import json
import re
from pathlib import Path

import pytest

from common import feeds, kt_prompts
from qwen import filters as F
from qwen import gold as G
from qwen import prompts as P

NOTE = "Physics lab on Thursday at 2 pm in Room 204. Bring the lab coat and the record book. Viva is next week."


def test_no_think_tag():
    assert not F.basic_ok("<think>hmm</think>Canberra.")[0]
    assert F.basic_ok("Canberra.", 1)[0]


def test_voice_rules():
    assert F.voice_ok("What's the capital of Australia?", "Canberra.")[0]
    assert not F.voice_ok("Hi there friend", "Certainly! Here is a long answer.")[0]
    assert not F.voice_ok("Tell me about space", "Space is big. " * 12)[0]      # too long
    assert not F.voice_ok("Tell me", "As an AI language model, I cannot.")[0]


def test_bullet_format():
    src = "The library will be open until 2 a.m. during exam week. Students need ID cards after midnight."
    good = "- The library is open until 2 a.m. in exam week.\n- Students need ID cards after midnight.\n- Levels 3 and 4 are for silent study."
    assert F.bullets_ok("- The library is open until 2 a.m. in exam week.\n- Students need ID cards after midnight.\n- The library is open late.", src)[0]
    assert not F.bullets_ok("- Only one bullet about the library hours.", src)[0]                       # too few
    assert not F.bullets_ok("The library is open late.\nStudents need cards.\nExams soon.", src)[0]       # no dashes
    assert not F.bullets_ok("- Aliens landed on the roof of the stadium yesterday.\n- Prices of gold fell sharply in Zurich.\n- The mayor resigned over a scandal.", src)[0]  # ungrounded
    assert F.bullets_ok(good, src + " Levels 3 and 4 are for silent study.")[0]


def test_paragraph_format():
    src = "Central bank holds rates. Battery charges in six minutes. Floods force thousands from homes. Tech firm cuts 1200 jobs."
    para = ("The central bank held interest rates steady while researchers showed a battery that charges in six minutes. "
            "Floods forced thousands of people from their homes, and a tech firm said it will cut 1,200 jobs.")
    assert F.paragraph_ok(para, src)[0]
    assert not F.paragraph_ok("- bullet\n- bullet", src)[0]
    assert not F.paragraph_ok("Too short.", src)[0]


def test_news_follows_the_apps_brief_prompt():
    kind = P.brief_kind()
    assert kind in ("bullets", "paragraph")
    assert ("bullet" in P.brief_system().lower()) == (kind == "bullets")


def test_note_grounding():
    ok, _ = F.note_answer_ok(NOTE, "Where is the physics lab?", "Room 204.", True)
    assert ok
    assert F.note_answer_ok(NOTE, "Who is the lab teacher?", "The note doesn't say.", False)[0]
    assert not F.note_answer_ok(NOTE, "Who is the lab teacher?", "Prof Sharma teaches the lab.", False)[0]   # invented
    assert not F.note_answer_ok(NOTE, "Where is the physics lab?", "The note doesn't say.", True)[0]       # wrongly refuses
    assert not F.note_answer_ok(NOTE, "Where is the lab?", "It is in the biology building on the third floor.", True)[0]  # ungrounded


def test_not_said_forms():
    for a in ["The note doesn't say.", "The note doesn't mention that.", "The note does not say."]:
        assert F.is_not_said(a), a
    assert not F.is_not_said("Room 204.")


def test_dedupe():
    rows = [{"messages": [{}, {"content": "Hello  World!"}, {}]}, {"messages": [{}, {"content": "hello world"}, {}]}, {"messages": [{}, {"content": "other"}, {}]}]
    assert len(F.dedupe(rows)) == 2


def test_prompts_come_from_the_app():
    import random
    now = P.random_now(random.Random(1))
    assert "S.A.F.E" in P.chat_system(now) and "{" not in P.chat_system(now)
    assert P.ask_note_system().startswith("You answer a question about the personal note")
    assert P.ask_note_user("N", " Q? ") == "Note:\nN\n\nQuestion: Q?"
    kt = (Path(kt_prompts.PROMPTS_KT)).read_text()
    assert 'Note:\\n${trimWords(text)}\\n\\nQuestion: ${question.trim()}' in kt   # the user-turn format mirrored in prompts.py


def test_gold_templates_parse_and_convert():
    import random
    g = G.load(include_examples=True)
    for skill in ("voice", "news", "notes"):
        assert len(g[skill]) >= 2, skill
        for row in g[skill]:
            c = G.to_chat(skill, row, random.Random(0))
            assert [m["role"] for m in c["messages"]] == ["system", "user", "assistant"]
            assert c["messages"][2]["content"].strip()
    # example rows are skipped in real training
    assert all(not r.get("example") for rs in G.load(False).values() for r in rs)
    # the template rows follow the filters they teach
    for row in g["news"]:
        src = P.brief_user(row["stories"]) if row["kind"] == "brief" else P.article_user(row["title"], row["text"])
        assert F.news_ok(row["kind"], row["output"], src, "bullets")[0], row["output"]
    for row in g["notes"]:
        if row["kind"] == "ask":
            assert F.note_answer_ok(row["note"], row["question"], row["output"], not F.is_not_said(row["output"]))[0]


def test_feed_urls_are_parsed_from_the_app():
    fl = feeds.parse_feed_list()
    assert len(fl) >= 15
    assert all(f.url.startswith("https://") for f in fl)
    assert {f.topic for f in fl} >= {"world", "tech", "science", "jobs"}


def test_rss_parser_handles_rss_and_atom():
    rss = b"<rss><channel><item><title>T1</title><description>&lt;p&gt;Hello &amp;amp; bye&lt;/p&gt;</description><link>http://x</link></item></channel></rss>"
    s = feeds.parse_rss(rss, "Src", "tech")
    assert s[0].title == "T1" and "Hello" in s[0].snippet and "<" not in s[0].snippet
    atom = b'<feed xmlns="http://www.w3.org/2005/Atom"><entry><title>A</title><summary>Sum</summary><link href="http://y"/></entry></feed>'
    assert feeds.parse_rss(atom, "S", "world")[0].link == "http://y"
    assert feeds.parse_rss(b"not xml", "S", "x") == []
