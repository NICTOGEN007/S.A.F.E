"""Terminal spot-check of generated rows.

    .venv-train/bin/python -m qwen.review --n 30 [--skill voice|news|notes]

Shows N random not-yet-reviewed rows. Keys: [a]ccept  [r]eject  [s]kip  [q]uit. Rejected rows are removed from the data file
(and saved to data/qwen/generated/rejected.jsonl); accepted rows are marked "reviewed": true.
"""
from __future__ import annotations

import argparse
import json
import random
import sys
import textwrap
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
GEN = ROOT / "data" / "qwen" / "generated"


def load(skill):
    p = GEN / f"{skill}.jsonl"
    return p, [json.loads(l) for l in p.read_text(encoding="utf-8").splitlines() if l.strip()] if p.exists() else []


def show(r):
    m = r["messages"]
    print("=" * 78)
    print(f"[{r['skill']}{' / ' + r['kind'] if r.get('kind') else ''}]")
    print("SYSTEM:", textwrap.shorten(m[0]["content"], 160))
    u = m[1]["content"]
    print("USER:\n" + textwrap.indent(u if len(u) < 1800 else u[:1800] + " ...", "   "))
    print("ANSWER:\n" + textwrap.indent(m[2]["content"], "   >> "))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--n", type=int, default=20)
    ap.add_argument("--skill", default=None)
    ap.add_argument("--seed", type=int, default=None)
    a = ap.parse_args()
    rng = random.Random(a.seed)
    skills = [a.skill] if a.skill else ["voice", "news", "notes"]
    data = {s: load(s) for s in skills}
    pool = [(s, i) for s, (_, rows) in data.items() for i, r in enumerate(rows) if not r.get("reviewed")]
    if not pool:
        print("nothing left to review")
        return
    picks = rng.sample(pool, min(a.n, len(pool)))
    rejected, acc = [], 0
    drop = {s: set() for s in skills}
    for k, (s, i) in enumerate(picks, 1):
        r = data[s][1][i]
        print(f"\n({k}/{len(picks)})")
        show(r)
        while True:
            c = input("[a]ccept / [r]eject / [s]kip / [q]uit > ").strip().lower()[:1]
            if c in ("a", "r", "s", "q"):
                break
        if c == "q":
            break
        if c == "a":
            r["reviewed"] = True
            acc += 1
        elif c == "r":
            drop[s].add(i)
            rejected.append(r)
    for s, (p, rows) in data.items():
        rows = [r for i, r in enumerate(rows) if i not in drop[s]]
        p.write_text("".join(json.dumps(r, ensure_ascii=False) + "\n" for r in rows), encoding="utf-8")
    if rejected:
        with (GEN / "rejected.jsonl").open("a", encoding="utf-8") as f:
            for r in rejected:
                f.write(json.dumps(r, ensure_ascii=False) + "\n")
    print(f"\naccepted {acc}, rejected {len(rejected)} (removed from the data files)")


if __name__ == "__main__":
    main()
