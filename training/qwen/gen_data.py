"""Generates Qwen training rows with local Ollama (qwen2.5:7b), few-shot from YOUR gold rows, then filters them.

    .venv-train/bin/python -m qwen.gen_data --n-voice 800 --n-news 500 --n-notes 700
    .venv-train/bin/python -m qwen.gen_data --smoke          # ~5 rows from the template (example) gold rows

Output: data/qwen/generated/{voice,news,notes}.jsonl, one row per line:
    {"skill", "messages": [system, user, assistant], "src": "gen", "reviewed": false}
Rejected rows are counted per reason in data/qwen/generated/stats.json. Then run `python -m qwen.review` to spot-check.
One Ollama request at a time, with thermal pauses (common/ollama.py).
"""
from __future__ import annotations

import argparse
import json
import random
import re
import sys
import time
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

from common import feeds, ollama  # noqa: E402
from qwen import filters as F  # noqa: E402
from qwen import gold as G  # noqa: E402
from qwen import prompts as P  # noqa: E402

VOICE_TOPICS = [
    "general knowledge (geography, history, science facts)", "school and college study help", "maths and unit conversions (small, exact)",
    "how things work, explained in two sentences", "things you cannot do offline: weather, live scores, today's news, prices, traffic",
    "things you cannot do: set alarms, make calls, open apps, search the internet, send messages", "questions about the person's private data you cannot see (their marks, schedule, messages, location)",
    "time and date questions (the system text gives you the current time)", "small talk and greetings", "advice on studying, sleep and focus, kept practical",
    "definitions of words and terms", "programming and computer basics", "health and safety questions where the right answer is a short sensible tip or 'ask a doctor'",
    "questions with a false premise, where you should say you don't think that's right or you don't know", "very obscure facts you should admit you don't know",
    "opinions and recommendations, answered briefly", "what S.A.F.E can and cannot do on the phone", "planning a study schedule or a day, briefly",
    "career and internship basics", "writing help: fix a sentence, give a synonym", "money basics for students", "famous people and inventions", "space and nature",
    "questions in casual Indian English with slightly wrong grammar",
]
NOTE_KINDS = [
    "a shopping list", "class notes from a lecture", "a to-do list for the week", "a travel plan with dates and places", "a recipe with quantities",
    "meeting notes with decisions and owners", "a budget with amounts", "a workout plan", "a list of project ideas", "an exam timetable",
    "a reminder-style note with a fake wifi password and fake locker code (obviously invented, not real)", "a packing list", "a birthday party plan",
    "book and movie recommendations", "a plan for a group assignment with names and deadlines", "phone numbers of made-up shops and people (invented)",
    "study notes about a science topic", "a hostel/room checklist", "gift ideas with prices", "a list of things to ask a professor",
]


def jchat(system, user, temperature=0.8, num_predict=900, few=None):
    msgs = [{"role": "system", "content": system}] + (few or []) + [{"role": "user", "content": user}]
    return ollama.chat_json(msgs, temperature=temperature, num_predict=num_predict)


def textchat(system, user, few=None, temperature=0.5, num_predict=400):
    msgs = [{"role": "system", "content": system}] + (few or []) + [{"role": "user", "content": user}]
    return ollama.chat(msgs, temperature=temperature, num_predict=num_predict).strip()


def row(skill, msgs, **extra):
    return {"skill": skill, "messages": msgs, "src": "gen", "reviewed": False, **extra}


# ------------------------------------------------------------------------------ voice
def gen_voice(gold_rows, n, rng, rej: Counter) -> list[dict]:
    out = []
    sys_prompt = ("You write training data for S.A.F.E, a small assistant that runs on a phone with no internet. Its voice: short, "
                  "direct, plain words, 1 to 3 sentences, no filler, no lists, no markdown. When it cannot know something (live info, the "
                  "person's private data, anything it is unsure of) it says \"I don't know\" and why in one line, and never makes things up. "
                  'Reply as JSON: {"pairs": [{"question": "...", "answer": "..."}]}')
    guard = 0
    while len(out) < n and guard < n * 4:
        guard += 1
        shots = rng.sample(gold_rows, min(len(gold_rows), 8))
        ex = "\n".join(json.dumps({"question": g["question"], "answer": g["answer"]}, ensure_ascii=False) for g in shots)
        topic = rng.choice(VOICE_TOPICS)
        user = f"Examples of the right style:\n{ex}\n\nWrite 6 NEW, different question/answer pairs about: {topic}.\nDo not repeat the examples."
        res = jchat(sys_prompt, user, temperature=0.9)
        for p in (res or {}).get("pairs", []) if isinstance(res, dict) else []:
            if not isinstance(p, dict) or not isinstance(p.get("question"), str) or not isinstance(p.get("answer"), str):
                rej["voice:bad_shape"] += 1
                continue
            q, a = p["question"].strip(), p["answer"].strip()
            ok, why = F.voice_ok(q, a)
            if not ok:
                rej[f"voice:{why}"] += 1
                continue
            out.append(row("voice", P.messages(P.chat_system(P.random_now(rng)), q, a)))
        print(f"[voice] {len(out)}/{n}", end="\r", flush=True)
    print()
    return out[:n]


# ------------------------------------------------------------------------------ news
def fewshot_turns(gold_news, kind, rng, k=2):
    pool = [g for g in gold_news if g["kind"] == kind]
    turns = []
    for g in rng.sample(pool, min(k, len(pool))):
        c = G.to_chat("news", g, rng)["messages"]
        turns += [c[1], c[2]]
    return turns


def get_stories(cache: Path, refresh=False):
    if cache.exists() and not refresh:
        stories = []
        for d in json.loads(cache.read_text()):
            body = d.pop("body", "")
            st = feeds.Story(**d)
            st.body = body  # type: ignore[attr-defined]  (fetch_stories adds it the same way)
            stories.append(st)
        return stories
    st = feeds.fetch_stories(per_feed=14)
    cache.parent.mkdir(parents=True, exist_ok=True)
    cache.write_text(json.dumps([s.__dict__ for s in st]))
    return st


def gen_news(gold_news, n, rng, rej: Counter, cache: Path) -> list[dict]:
    stories = get_stories(cache)
    if len(stories) < 20:
        print("[news] could not fetch enough real feed items; skipping news")
        return []
    kind_brief = P.brief_kind()
    out = []
    n_brief = int(n * 0.6)
    guard = 0
    while sum(1 for r in out if r["kind"] == "brief") < n_brief and guard < n_brief * 5:
        guard += 1
        pool = rng.sample(stories, min(13, len(stories)))
        data = [{"title": s.title, "source": s.source, "snippet": s.snippet if rng.random() < 0.85 else ""} for s in pool]
        user = P.brief_user(data)
        few = fewshot_turns(gold_news, "brief", rng)
        try:
            text = textchat(P.brief_system(), user, few, num_predict=380)
        except RuntimeError as e:
            print("ollama error:", e)
            break
        ok, why = F.news_ok("brief", text, user, kind_brief)
        if not ok:
            rej[f"news-brief:{why}"] += 1
            continue
        out.append({**row("news", P.messages(P.brief_system(), user, text)), "kind": "brief"})
        print(f"[news] brief {len(out)}/{n_brief}", end="\r", flush=True)
    print()
    # articles: use full article text when the page gives it, else the longest feed snippet/body
    arts = [s for s in stories if s.source != "Hacker News"]   # HN items link to random sites (GitHub pages, forums), not articles
    rng.shuffle(arts)
    n_art = n - len([r for r in out if r["kind"] == "brief"])
    for s in arts:
        if len([r for r in out if r["kind"] == "article"]) >= n_art:
            break
        text = ""
        if s.link:
            text = feeds.fetch_article_text(s.link)
        body = getattr(s, "body", "") or ""
        if len(text.split()) < 120:
            text = body if len(body.split()) >= 120 else text
        if len(text.split()) < 120:
            rej["news-article:no usable text"] += 1
            continue
        user = P.article_user(s.title, text)
        few = fewshot_turns(gold_news, "article", rng)
        try:
            ans = textchat(P.article_system(), user, few, num_predict=300)
        except RuntimeError as e:
            print("ollama error:", e)
            break
        ok, why = F.news_ok("article", ans, user, kind_brief)
        if not ok:
            rej[f"news-article:{why}"] += 1
            continue
        out.append({**row("news", P.messages(P.article_system(), user, ans)), "kind": "article"})
        print(f"[news] article {len(out)}", end="\r", flush=True)
    print()
    return out


# ------------------------------------------------------------------------------ notes
NOT_SAID_ANSWERS = ["The note doesn't say.", "The note doesn't say.", "The note doesn't say.", "The note doesn't say that.",
                    "The note doesn't mention that.", "The note doesn't say."]


def gen_notes(gold_notes, n, rng, rej: Counter) -> list[dict]:
    out = []
    asks = [g for g in gold_notes if g["kind"] == "ask"]
    note_sys = ("You write SYNTHETIC personal notes that a student might save on a phone. Everything must be invented: no real names of "
                "private people, no real passwords, numbers or addresses. Casual style, sometimes messy, 30 to 150 words. "
                'Reply as JSON: {"notes": ["...", "...", "..."]}')
    qa_sys = ("You write questions about a note for testing a small assistant. Reply as JSON: "
              '{"answerable": [{"question": "...", "answer": "..."}], "unanswerable": ["..."]}. '
              "answerable: 2 questions the note clearly answers; the answer is short (under 15 words) and uses the note's own words. "
              "unanswerable: 2 plausible questions about the same topic that the note does NOT answer at all.")
    guard = 0
    while len(out) < n and guard < n:
        guard += 1
        kind = rng.choice(NOTE_KINDS)
        res = jchat(note_sys, f"Write 3 different notes. Kind: {kind}.", temperature=0.95, num_predict=900)
        for note in (res or {}).get("notes", []) if isinstance(res, dict) else []:
            if not isinstance(note, str) or not 20 <= len(note.split()) <= 220:
                rej["notes:bad note"] += 1
                continue
            ok, why = F.basic_ok(note, 20, 220)
            if not ok:
                rej[f"notes:note {why}"] += 1
                continue
            # (a) summary
            few = []
            sm = [g for g in gold_notes if g["kind"] == "summary"]
            for g in rng.sample(sm, min(2, len(sm))):
                c = G.to_chat("notes", g, rng)["messages"]
                few += [c[1], c[2]]
            try:
                summ = textchat(P.note_system(), P.note_user(note), few, num_predict=300)
                ok, why = F.bullets_ok(summ, note)
                if ok:
                    out.append({**row("notes", P.messages(P.note_system(), P.note_user(note), summ)), "kind": "summary"})
                else:
                    rej[f"notes-summary:{why}"] += 1
                qa = jchat(qa_sys, f"Note:\n{note}", temperature=0.5, num_predict=500)
            except RuntimeError as e:
                print("ollama error:", e)
                return out
            if not isinstance(qa, dict):
                rej["notes-ask:bad json"] += 1
                continue
            for item in qa.get("answerable", [])[:2]:
                if not isinstance(item, dict) or not isinstance(item.get("question"), str) or not isinstance(item.get("answer"), str):
                    continue
                q, a = item["question"].strip(), item["answer"].strip()
                ok, why = F.note_answer_ok(note, q, a, True)
                if not ok:
                    rej[f"notes-ask:{why}"] += 1
                    continue
                out.append({**row("notes", P.messages(P.ask_note_system(), P.ask_note_user(note, q), a)), "kind": "ask-answerable"})
            for q in qa.get("unanswerable", [])[:2]:
                if not isinstance(q, str) or len(q.split()) < 3:
                    continue
                # verify with a second, strict pass that the note really does not contain the answer
                check = ollama.chat([{"role": "system", "content": "Answer the question using ONLY the note. If the note does not contain the answer, "
                                      "reply exactly NOT_IN_NOTE and nothing else."}, {"role": "user", "content": P.ask_note_user(note, q)}],
                                    temperature=0.0, num_predict=40).strip()
                if "NOT_IN_NOTE" not in check:
                    rej["notes-ask:unanswerable was answerable"] += 1
                    continue
                a = rng.choice(NOT_SAID_ANSWERS)
                ok, why = F.note_answer_ok(note, q, a, False)
                if ok:
                    out.append({**row("notes", P.messages(P.ask_note_system(), P.ask_note_user(note, q.strip()), a)), "kind": "ask-unanswerable"})
            print(f"[notes] {len(out)}/{n}", end="\r", flush=True)
            if len(out) >= n:
                break
    print()
    return out[:n]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--n-voice", type=int, default=800)
    ap.add_argument("--n-news", type=int, default=500)
    ap.add_argument("--n-notes", type=int, default=700)
    ap.add_argument("--out", default=str(ROOT / "data" / "qwen" / "generated"))
    ap.add_argument("--smoke", action="store_true", help="tiny run from the template (example) gold rows")
    ap.add_argument("--skills", default="voice,news,notes")
    ap.add_argument("--seed", type=int, default=11)
    a = ap.parse_args()
    if not ollama.available():
        sys.exit("Ollama is not running at http://localhost:11434")
    rng = random.Random(a.seed)
    g = G.load(include_examples=a.smoke)
    if a.smoke:
        a.n_voice, a.n_news, a.n_notes = 2, 2, 4
    skills = a.skills.split(",")
    for s, need in (("voice", 5), ("news", 3), ("notes", 3)):
        if s in skills and len(g[s]) < (1 if a.smoke else need):
            print(f"[warn] gold/{s}.jsonl has only {len(g[s])} real rows (want at least {need}); the few-shot examples will be thin")
        if s in skills and not g[s]:
            sys.exit(f"gold/{s}.jsonl has no usable rows. Fill it in (see gold/README.md) or use --smoke.")
    out = Path(a.out)
    out.mkdir(parents=True, exist_ok=True)
    rej: Counter = Counter()
    t0 = time.time()
    stats = {}

    def save(s, rows):  # written as soon as each skill is done, so a later crash can't lose it
        rows = F.dedupe(rows)
        with (out / f"{s}.jsonl").open("w", encoding="utf-8") as f:
            for r in rows:
                f.write(json.dumps(r, ensure_ascii=False) + "\n")
        stats[s] = len(rows)
        print(f"[{s}] saved {len(rows)} rows", flush=True)

    if "voice" in skills:
        save("voice", gen_voice(g["voice"], a.n_voice, rng, rej))
    if "news" in skills:
        save("news", gen_news(g["news"], a.n_news, rng, rej, ROOT / "data" / "qwen" / "feeds_cache.json"))
    if "notes" in skills:
        save("notes", gen_notes(g["notes"], a.n_notes, rng, rej))
    stats["seconds"] = round(time.time() - t0)
    stats["rejected"] = dict(rej.most_common())
    (out / "stats.json").write_text(json.dumps(stats, indent=1))
    print(json.dumps(stats, indent=1))
    ollama.unload()


if __name__ == "__main__":
    main()
