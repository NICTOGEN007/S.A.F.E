"""Generates the FunctionGemma dataset. Labels come from code (exact); Ollama only rewords the user sentence, and a
paraphrase is kept only if a validator confirms the key values still appear.

    python -m functiongemma.gen_data --n-train 5000 --n-eval 500 --paraphrase 700
    python -m functiongemma.gen_data --n-train 5000 --n-eval 500 --no-paraphrase --show 20   # templates only, no Ollama

Reads the tools from the app's tools.json (never a copy) and one template module per tool. Writes
data/functiongemma/{train,eval}.jsonl in Google's mobile-actions layout ({"tools","messages","metadata"}) plus stats.json.
"""
from __future__ import annotations

import argparse
import json
import random
import re
import sys
import time
from collections import Counter
from datetime import datetime, timedelta
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

from common import kt_prompts, ollama  # noqa: E402
from common.tools import load_tools, tool_names  # noqa: E402
from functiongemma import templates  # noqa: E402
from functiongemma.templates import negatives  # noqa: E402
from functiongemma.templates._base import Ctx, appears_verbatim  # noqa: E402

PARA_SYSTEM = (
    "You rewrite short requests that a person types or says to a phone assistant. Rewrite the request in 3 DIFFERENT ways a real "
    "person might say it: casual, short, some with missing punctuation, some in Indian English. Keep every detail exactly: the task, "
    "the time, the day or date, and any repeat days. Do not add details. Do not answer the request. "
    'Reply as JSON: {"variants": ["...", "...", "..."]}'
)


def asaid_ok(mods, tool, text: str, args: dict) -> bool:
    """Values the model copies from the sentence (a template's AS_SAID, e.g. a reminder's time and date) must still appear
    in `text` word for word, case aside. The label of such a row is the phrase itself, so a reworded sentence that
    dropped or changed the phrase would teach the model to invent it."""
    keys = getattr(mods.get(tool), "AS_SAID", ()) if tool else ()
    return appears_verbatim(text, [args[k] for k in keys if isinstance(args.get(k), str)])


def drop_unsaid(mods, rows: list[dict]) -> tuple[list[dict], int]:
    """Final pass over every kept row, whatever made it (template, paraphrase, google/mobile-actions)."""
    kept = []
    for r in rows:
        tool = r["meta"]["tool"]
        if tool and not asaid_ok(mods, tool, r["messages"][1]["content"], r["messages"][2]["tool_calls"][0]["function"]["arguments"]):
            continue
        kept.append(r)
    return kept, len(rows) - len(kept)


def random_now(rng: random.Random) -> datetime:
    base = datetime(2026, 11, 27)
    return base + timedelta(days=rng.randint(0, 400), hours=rng.randint(0, 23), minutes=rng.randint(0, 59), seconds=rng.randint(0, 59))


def make_row(tools, now: datetime, user: str, assistant: dict, split: str, meta: dict) -> dict:
    return {
        "tools": tools,
        "messages": [
            {"role": "developer", "content": kt_prompts.action_system(now)},
            {"role": "user", "content": user},
            assistant,
        ],
        "metadata": split,
        "meta": meta,
    }


def call_msg(name: str, args: dict) -> dict:
    return {"role": "assistant", "tool_calls": [{"function": {"name": name, "arguments": args}}]}


def row_key(row: dict) -> tuple:
    a = row["messages"][2]
    return (row["messages"][1]["content"].lower().strip(), json.dumps(a, sort_keys=True))


def generate_split(tools, mods, split: str, n: int, neg_share: float, rng: random.Random, seen: set) -> list[dict]:
    names = list(mods)
    weights = [getattr(mods[t], "WEIGHT", 1.0) for t in names]
    rows: list[dict] = []
    tries = 0
    n_neg = int(n * neg_share)
    n_pos = n - n_neg
    counts = Counter()
    while len(rows) < n and tries < n * 60:
        tries += 1
        need_neg = sum(1 for r in rows if r["meta"]["tool"] is None)
        want_neg = need_neg < n_neg and (len(rows) - need_neg >= n_pos or rng.random() < neg_share)
        ctx = Ctx(rng, split, random_now(rng))
        if want_neg:
            ex = negatives.generate(ctx)
            msg = {"role": "assistant", "content": ex.reply}
            row = make_row(tools, ctx.now, ex.user, msg, split, {"tool": None, "kind": ex.kind, "src": "template"})
        elif len(rows) - need_neg >= n_pos:
            continue
        else:
            t = rng.choices(names, weights=weights, k=1)[0]
            ex = mods[t].generate(ctx)
            row = make_row(tools, ctx.now, ex.user, call_msg(ex.tool, ex.args), split, {"tool": ex.tool, "kind": "call", "src": "template"})
        k = row_key(row)
        if k in seen:
            continue
        seen.add(k)
        rows.append(row)
        counts[row["meta"]["tool"]] += 1
    return rows


def paraphrase_rows(tools, mods, rows: list[dict], count: int, minutes: float, rng: random.Random, seen: set) -> tuple[list[dict], dict]:
    """Reword `count` train rows with Ollama; keep only the variants the validator accepts. Sequential, thermal-aware."""
    cand = [r for r in rows if r["meta"]["tool"] and hasattr(mods[r["meta"]["tool"]], "validate_paraphrase")
            and mods[r["meta"]["tool"]].validate_paraphrase.__code__.co_code != (lambda t, a: False).__code__.co_code]
    # skip tools whose validator always says no (create_note)
    cand = [r for r in cand if r["meta"]["tool"] != "create_note"]
    # reminders are the hard ones: oversample them
    rem = [r for r in cand if r["meta"]["tool"] == "create_reminder"]
    oth = [r for r in cand if r["meta"]["tool"] != "create_reminder"]
    rng.shuffle(rem)
    rng.shuffle(oth)
    picks = rem[: int(count * 0.7)] + oth[: count - int(count * 0.7)]
    rng.shuffle(picks)
    out, stats = [], Counter()
    deadline = time.monotonic() + minutes * 60
    for i, r in enumerate(picks):
        if time.monotonic() > deadline:
            print(f"[paraphrase] time budget reached after {i} requests")
            break
        tool = r["meta"]["tool"]
        call = r["messages"][2]["tool_calls"][0]["function"]
        orig = r["messages"][1]["content"]
        try:
            res = ollama.chat_json([{"role": "system", "content": PARA_SYSTEM}, {"role": "user", "content": orig}],
                                   temperature=0.9, num_predict=200)
        except RuntimeError as e:
            print("[paraphrase] ollama error:", e)
            break
        variants = (res or {}).get("variants") if isinstance(res, dict) else None
        if not isinstance(variants, list):
            stats["bad_json"] += 1
            continue
        kept = 0
        for v in variants[:3]:
            stats["proposed"] += 1
            if not isinstance(v, str) or not v.strip():
                continue
            v = " ".join(v.split())
            if v.lower() == orig.lower() or len(v) < 6:
                stats["same"] += 1
                continue
            if not asaid_ok(mods, tool, v, call["arguments"]):
                stats["dropped_as_said_changed"] += 1
                continue
            if not mods[tool].validate_paraphrase(v, call["arguments"]):
                stats["rejected_by_validator"] += 1
                continue
            nr = json.loads(json.dumps(r))
            nr["messages"][1]["content"] = v
            nr["meta"] = {**r["meta"], "src": "paraphrase", "orig": orig}
            k = row_key(nr)
            if k in seen:
                stats["dup"] += 1
                continue
            seen.add(k)
            out.append(nr)
            kept += 1
            stats["kept"] += 1
            if kept >= 2:
                break
        if (i + 1) % 50 == 0:
            print(f"[paraphrase] {i+1}/{len(picks)} requests, kept {stats['kept']} of {stats['proposed']} proposed", flush=True)
    return out, dict(stats)


def mix_google(tools, n: int, rng: random.Random, seen: set) -> list[dict]:
    """Optionally adds flashlight on/off rows from google/mobile-actions. Only rows whose calls are tools we also have are
    used, and our tools + our developer text replace theirs, so the prompt format stays ours."""
    from huggingface_hub import hf_hub_download
    ours = set(tool_names(tools))
    path = hf_hub_download(repo_id="google/mobile-actions", filename="dataset.jsonl", repo_type="dataset")
    rows = []
    for line in Path(path).read_text(encoding="utf-8").splitlines():
        d = json.loads(line)
        if d.get("metadata") != "train":
            continue
        msgs = d["messages"]
        calls = [tc["function"] for m in msgs if m["role"] == "assistant" for tc in m.get("tool_calls", [])]
        if len(calls) != 1 or calls[0]["name"] not in ours or calls[0]["arguments"]:
            continue
        if calls[0]["name"] not in ("turn_on_flashlight", "turn_off_flashlight"):
            continue
        user = next(m["content"] for m in msgs if m["role"] == "user")
        if re.search(r"remind|reminder|alarm|schedule", user, re.I):
            continue  # reminder-like sentences carry a time we would have to label as said; not worth the risk
        rows.append((user, calls[0]["name"]))
    rng.shuffle(rows)
    out = []
    for user, name in rows[:n * 3]:
        now = random_now(rng)
        row = make_row(tools, now, user, call_msg(name, {}), "train", {"tool": name, "kind": "call", "src": "google"})
        k = row_key(row)
        if k not in seen:
            seen.add(k)
            out.append(row)
        if len(out) >= n:
            break
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--tools", default=None, help="path to tools.json (default: the app's)")
    ap.add_argument("--out", default=str(ROOT / "data" / "functiongemma"))
    ap.add_argument("--n-train", type=int, default=5000)
    ap.add_argument("--n-eval", type=int, default=500)
    ap.add_argument("--neg-share", type=float, default=0.2)
    ap.add_argument("--paraphrase", type=int, default=0, help="how many train rows to send to Ollama for rewording")
    ap.add_argument("--no-paraphrase", action="store_true", help="templates only: never contact Ollama (overrides --paraphrase)")
    ap.add_argument("--show", type=int, default=0, help="print this many generated create_reminder rows (user text -> arguments)")
    ap.add_argument("--paraphrase-minutes", type=float, default=35)
    ap.add_argument("--mix-google", type=int, default=0, help="flashlight rows to take from google/mobile-actions")
    ap.add_argument("--seed", type=int, default=7)
    a = ap.parse_args()

    tools = load_tools(a.tools)
    names = tool_names(tools)
    mods = templates.load(names)
    print("tools:", names)
    rng = random.Random(a.seed)
    seen: set = set()
    train = generate_split(tools, mods, "train", a.n_train, a.neg_share, rng, seen)
    ev = generate_split(tools, mods, "eval", a.n_eval, a.neg_share, rng, seen)
    stats = {"template_train": len(train), "template_eval": len(ev)}

    if a.mix_google:
        g = mix_google(tools, a.mix_google, rng, seen)
        train += g
        stats["google_mixed"] = len(g)
    if a.no_paraphrase:
        a.paraphrase = 0
    if a.paraphrase:
        if not ollama.available():
            sys.exit("Ollama is not running at http://localhost:11434 (start it, or use --paraphrase 0)")
        para, pstats = paraphrase_rows(tools, mods, train, a.paraphrase, a.paraphrase_minutes, rng, seen)
        train += para
        stats["paraphrase"] = pstats
        ollama.unload()
    train, dropped_train = drop_unsaid(mods, train)
    ev, dropped_eval = drop_unsaid(mods, ev)
    stats["dropped_as_said_train"], stats["dropped_as_said_eval"] = dropped_train, dropped_eval
    rng.shuffle(train)
    out = Path(a.out)
    out.mkdir(parents=True, exist_ok=True)
    for name, rows in (("train", train), ("eval", ev)):
        with (out / f"{name}.jsonl").open("w", encoding="utf-8") as f:
            for r in rows:
                f.write(json.dumps(r, ensure_ascii=False) + "\n")
    stats["train_total"], stats["eval_total"] = len(train), len(ev)
    stats["train_by_tool"] = dict(Counter(str(r["meta"]["tool"]) for r in train))
    stats["eval_by_tool"] = dict(Counter(str(r["meta"]["tool"]) for r in ev))
    stats["train_by_src"] = dict(Counter(r["meta"]["src"] for r in train))
    stats["negative_share_train"] = round(sum(1 for r in train if r["meta"]["tool"] is None) / max(1, len(train)), 3)
    (out / "stats.json").write_text(json.dumps(stats, indent=2))
    print(json.dumps(stats, indent=2))
    if a.show:
        rem = [r for r in train if r["meta"]["tool"] == "create_reminder"][:a.show]
        for r in rem:
            print(f"  {r['messages'][1]['content']!r}\n      -> {json.dumps(r['messages'][2]['tool_calls'][0]['function']['arguments'], ensure_ascii=False)}")


if __name__ == "__main__":
    main()
