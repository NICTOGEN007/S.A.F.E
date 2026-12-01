"""Proposes labels for the lines in phrasings.txt using local Ollama (qwen2.5:7b) and the app's tools.json.
You confirm or fix them: the proposals are written to gold/phrasings.proposed.txt and never used for training.
Run:  .venv-train/bin/python gold/propose_labels.py [--in gold/phrasings.txt] [--out gold/phrasings.proposed.txt]"""
import argparse
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
from common import ollama  # noqa: E402
from common.tools import load_tools  # noqa: E402

SYSTEM = ("You label phone-assistant requests. Given the list of tools and one user sentence, answer as JSON "
          '{"tool": "<tool name or none>", "args": {...}}. Use "none" when the sentence is not a request for one of the tools. '
          "For create_reminder: title = short task in sentence case, no time or day words; time = the time EXACTLY as said "
          "(6pm, half past 10, 20.35, noon), left out if none was said; date = the day EXACTLY as said (tomorrow, friday, "
          "next monday, 20/4, march 3rd), left out if none was said; repeat_days = list of mon..sun only for repeating "
          "reminders. Copy the words, never convert or calculate. Tools:\n")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--inp", default=str(ROOT / "gold" / "phrasings.txt"))
    ap.add_argument("--out", default=str(ROOT / "gold" / "phrasings.proposed.txt"))
    a = ap.parse_args()
    tools = json.dumps(load_tools(), indent=1)
    lines = [l.rstrip("\n") for l in Path(a.inp).read_text(encoding="utf-8").splitlines()]
    out = ["# PROPOSED labels: check each line, fix it, then move it to gold/phrasings.labeled.txt"]
    for l in lines:
        if not l.strip() or l.startswith("#") or "\t" in l:
            continue
        res = ollama.chat_json([{"role": "system", "content": SYSTEM + tools}, {"role": "user", "content": l}], temperature=0.0, num_predict=150)
        tool = (res or {}).get("tool", "none")
        args = (res or {}).get("args", {}) if tool != "none" else {}
        out.append(f"{l}\t{tool}\t{json.dumps(args, ensure_ascii=False)}")
        print(out[-1])
    Path(a.out).write_text("\n".join(out) + "\n", encoding="utf-8")
    ollama.unload()
    print("written", a.out)


if __name__ == "__main__":
    main()
