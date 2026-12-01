"""Evaluates a FunctionGemma checkpoint (or the base model) on the eval split.

Reports, per tool and overall: exact match on function name + arguments (raw, character for character), NORMALIZED match
(a reminder's time and date compared by meaning with the app's own phrase reader, title ignoring case and spacing; this is
the number that matters because the app normalizes the same way), a lenient match (case/punctuation-insensitive text),
the false-trigger rate on negatives (a call where there should be none), the miss rate on positives. See scoring.py.

    python -m functiongemma.eval --model out/functiongemma/checkpoint --tag after
    python -m functiongemma.eval --model google/functiongemma-270m-it --tag before
    python -m functiongemma.eval --model ... --gold gold/phrasings.txt    # your own phrasings (lines "text<TAB>tool<TAB>{json args}")
"""
from __future__ import annotations

import argparse
import json
import sys
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

from common import thermal  # noqa: E402

thermal.limit_threads(8)

import torch  # noqa: E402
from transformers import AutoModelForCausalLM, AutoTokenizer  # noqa: E402

from functiongemma import fmt  # noqa: E402
from functiongemma.scoring import score  # noqa: E402


def generate(model, tok, prompts, batch=16, max_new=96, tag="eval"):
    outs = []
    t = thermal.Thermal(f"fg-eval-{tag}", background=True)
    tok.padding_side = "left"
    for i in range(0, len(prompts), batch):
        t.wait_if_hot()
        chunk = prompts[i:i + batch]
        enc = tok(chunk, return_tensors="pt", padding=True, add_special_tokens=False).to(model.device)
        with torch.no_grad():
            gen = model.generate(**enc, max_new_tokens=max_new, do_sample=False, pad_token_id=tok.pad_token_id)
        for g in gen[:, enc["input_ids"].shape[1]:]:
            outs.append(tok.decode(g, skip_special_tokens=False).replace("<pad>", ""))
        print(f"  {min(i + batch, len(prompts))}/{len(prompts)}", end="\r", flush=True)
    print()
    return outs


def load_gold(path: Path):
    """Lines: `text<TAB>tool<TAB>json-args` are labelled; lines with only text are skipped (propose labels with
    gold/propose_labels.py first). Lines starting with # are comments."""
    rows = []
    for line in path.read_text(encoding="utf-8").splitlines():
        if not line.strip() or line.startswith("#"):
            continue
        parts = line.split("\t")
        if len(parts) < 2:
            continue
        text, tool = parts[0].strip(), parts[1].strip()
        args = json.loads(parts[2]) if len(parts) > 2 and parts[2].strip() else {}
        msg = {"role": "assistant", "tool_calls": [{"function": {"name": tool, "arguments": args}}]} if tool and tool != "none" else \
              {"role": "assistant", "content": "-"}
        rows.append({"messages": [None, {"role": "user", "content": text}, msg], "meta": {}})
    return rows


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", default=str(ROOT / "out" / "functiongemma" / "checkpoint"))
    ap.add_argument("--data", default=str(ROOT / "data" / "functiongemma"))
    ap.add_argument("--tag", default="after")
    ap.add_argument("--limit", type=int, default=0)
    ap.add_argument("--gold", default=None)
    a = ap.parse_args()

    tok = AutoTokenizer.from_pretrained(a.model)
    model = AutoModelForCausalLM.from_pretrained(a.model, device_map="auto", dtype=torch.bfloat16, attn_implementation="eager").eval()
    rows = [json.loads(l) for l in (Path(a.data) / "eval.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
    if a.limit:
        rows = rows[:a.limit]
    shape = fmt.pick_tool_shape(tok, rows[0])
    prompts = [fmt.prompt_completion(tok, r, shape)[0] for r in rows]
    outs = generate(model, tok, prompts, tag=a.tag)
    res, fails = score(rows, outs)
    out_dir = ROOT / "out" / "functiongemma"
    out_dir.mkdir(parents=True, exist_ok=True)
    (out_dir / f"eval_{a.tag}.json").write_text(json.dumps({"summary": res, "failures": fails[:200]}, indent=1, default=str))
    print(json.dumps(res, indent=1))
    print(f"RAW exact {res['exact_match']:.3f} | NORMALIZED exact {res['normalized_match']:.3f} | name {res['name_match']:.3f}")
    rem = res["per_tool"].get("create_reminder")
    if rem:
        print(f"create_reminder: raw {rem['exact_rate']:.3f} | normalized {rem['normalized_rate']:.3f} (n={rem['n']})")
    print("first failures:")
    for f in fails[:8]:
        print("  ", json.dumps(f, default=str)[:300])
    if a.gold:
        g = load_gold(Path(a.gold))
        if g:
            base = rows[0]
            for r in g:
                r["messages"][0] = base["messages"][0]
                r["tools"] = base["tools"]
            gouts = generate(model, tok, [fmt.prompt_completion(tok, r, shape)[0] for r in g], tag=a.tag + "-gold")
            gres, gfails = score(g, gouts)
            print("GOLD phrasings:", json.dumps({k: v for k, v in gres.items() if k != "per_tool"}))
            (out_dir / f"eval_gold_{a.tag}.json").write_text(json.dumps({"summary": gres, "failures": gfails}, indent=1, default=str))


if __name__ == "__main__":
    main()
