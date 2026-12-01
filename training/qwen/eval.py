"""Checks the chat model on the held-out slice: no <think>, the format the app asks for, grounding, short voice.

    .venv-train/bin/python -m qwen.eval --model out/qwen/merged --tag after
    .venv-train/bin/python -m qwen.eval --model Qwen/Qwen3.5-0.8B --tag before
"""
from __future__ import annotations

import argparse
import json
import random
import sys
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

from common import thermal  # noqa: E402

thermal.limit_threads(8)

import torch  # noqa: E402
from transformers import AutoModelForCausalLM, AutoTokenizer  # noqa: E402

from qwen import data as D  # noqa: E402
from qwen import filters as F  # noqa: E402
from qwen import fmt  # noqa: E402
from qwen import prompts as P  # noqa: E402


def check(row, out: str) -> tuple[bool, str]:
    skill, kind = row["skill"], row.get("kind", "")
    user = row["messages"][1]["content"]
    if "<think" in out or "</think" in out:
        return False, "think tag in output"
    if skill == "voice":
        return F.voice_ok(user, out)
    if skill == "news":
        k = "brief" if row["messages"][0]["content"] == P.brief_system() else "article"
        return F.news_ok(k, out, user, P.brief_kind())
    if row["messages"][0]["content"] == P.note_system():
        return F.bullets_ok(out, user)
    ans_expected = row["messages"][2]["content"]
    answerable = not F.is_not_said(ans_expected)
    note = user.split("\n\nQuestion:")[0]
    return F.note_answer_ok(note, user, out, answerable)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", default=str(ROOT / "out" / "qwen" / "merged"))
    ap.add_argument("--tag", default="after")
    ap.add_argument("--limit", type=int, default=60)
    ap.add_argument("--smoke", action="store_true")
    a = ap.parse_args()
    rng = random.Random(5)
    train_rows, rows = D.build(rng, include_examples=a.smoke)
    if not rows and a.smoke:
        rows = train_rows[::5]   # smoke test: too few rows to hold any out, just check the pipeline runs
    rows = rows[:a.limit]
    if not rows:
        sys.exit("no eval rows yet (write gold rows and generate data first, or use --smoke)")
    tok = AutoTokenizer.from_pretrained(a.model)
    model = AutoModelForCausalLM.from_pretrained(a.model, dtype=torch.bfloat16, device_map="auto").eval()
    th = thermal.Thermal(f"qwen-eval-{a.tag}", background=True)
    stats = defaultdict(lambda: [0, 0])
    shown = []
    for r in rows:
        th.wait_if_hot()
        prompt = fmt.prompt_only(tok, r["messages"][:-1])
        enc = tok(prompt, return_tensors="pt", add_special_tokens=False).to(model.device)
        with torch.no_grad():
            g = model.generate(**enc, max_new_tokens=300, do_sample=False, pad_token_id=tok.pad_token_id or tok.eos_token_id)
        out = tok.decode(g[0, enc["input_ids"].shape[1]:], skip_special_tokens=True).strip()
        ok, why = check(r, out)
        key = r["skill"] + (":" + r["kind"] if r.get("kind") else "")
        stats[key][0] += 1
        stats[key][1] += ok
        if len(shown) < 6 or not ok and len(shown) < 14:
            shown.append({"skill": key, "ok": ok, "why": why, "user": r["messages"][1]["content"][:200], "out": out[:300]})
    res = {k: {"n": n, "pass": p, "rate": round(p / n, 3)} for k, (n, p) in stats.items()}
    print(json.dumps(res, indent=1))
    for s in shown:
        print(json.dumps(s, ensure_ascii=False))
    out_dir = ROOT / "out" / "qwen"
    out_dir.mkdir(parents=True, exist_ok=True)
    (out_dir / f"eval_{a.tag}.json").write_text(json.dumps({"summary": res, "samples": shown}, indent=1, ensure_ascii=False))


if __name__ == "__main__":
    main()
