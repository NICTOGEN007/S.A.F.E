"""Writes N eval prompts (rendered with the real FunctionGemma chat template) for checking a built .litertlm on this PC
with functiongemma/run_litertlm.py (which runs in the small `run` env without torch/transformers)."""
import json
import random
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
from transformers import AutoTokenizer  # noqa: E402

from functiongemma import fmt  # noqa: E402

n = int(sys.argv[1]) if len(sys.argv) > 1 else 40
rows = [json.loads(l) for l in (ROOT / "data/functiongemma/eval.jsonl").read_text().splitlines()]
random.Random(1).shuffle(rows)
tok = AutoTokenizer.from_pretrained(str(ROOT / "out/functiongemma/checkpoint"))
shape = fmt.pick_tool_shape(tok, rows[0])
out = []
for r in rows[:n]:
    out.append({"user": r["messages"][1]["content"], "prompt": fmt.prompt_completion(tok, r, shape)[0], "want": r["messages"][2]})
(ROOT / "out/functiongemma/litert_check_prompts.json").write_text(json.dumps(out, indent=1))
print("wrote", len(out))
