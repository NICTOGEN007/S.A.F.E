"""Writes the tool declarations exactly as training rendered them, for the app.

The phone engine's own FunctionGemma template lays the tools out differently from the Hugging Face template the model is
trained with (other key order, `type` first, blank lines), and the model then drops optional fields such as the
reminder time (75% vs 95% exact on reminders). So the app builds the training prompt itself and runs it raw: it needs
this block, rendered once from tools.json with the real chat template.

    .venv-train/bin/python -m functiongemma.render_decls        # after changing tools.json
"""
from __future__ import annotations

import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
from common.tools import load_tools  # noqa: E402
from functiongemma import fmt  # noqa: E402

OUT = ROOT.parent / "android/app/src/main/assets/ai/tools.prompt.txt"
# one whole prompt as training renders it, for the app's ActionPromptTest
EXAMPLE = ROOT.parent / "android/app/src/test/resources/ai/action_prompt_example.json"
START, END = "<start_function_declaration>", "<end_function_declaration>"


def render(tok) -> str:
    tools = load_tools()
    row = {"tools": tools, "messages": [{"role": "developer", "content": "SYSTEM"}, {"role": "user", "content": "USER"},
                                        {"role": "assistant", "content": "x"}]}
    shape = fmt.pick_tool_shape(tok, row)
    prompt, _ = fmt.prompt_completion(tok, row, shape)
    i, j = prompt.index(START), prompt.rindex(END) + len(END)
    # the app joins: "<bos><start_of_turn>developer\n" + system + block + "<end_of_turn>\n<start_of_turn>user\n" + user + ...
    assert prompt[:i].endswith("SYSTEM") and prompt[j:].startswith("<end_of_turn>\n<start_of_turn>user\nUSER"), prompt
    return prompt[i:j]


def tokenizer():
    from transformers import AutoTokenizer
    ck = ROOT / "out/functiongemma/checkpoint"
    return AutoTokenizer.from_pretrained(str(ck) if (ck / "tokenizer.json").exists() else "google/functiongemma-270m-it")


def example(tok) -> dict:
    """Prompts.action's system text at a fixed time, a capitalised sentence, and the training prompt for them."""
    import json  # noqa: F401
    from datetime import datetime
    from common import kt_prompts
    system = kt_prompts.action_system(datetime(2026, 11, 27, 16, 30, 0))
    user = "remind me to call Mum at 6pm tomorrow"
    row = {"tools": load_tools(), "messages": [{"role": "developer", "content": system}, {"role": "user", "content": user},
                                               {"role": "assistant", "content": "x"}]}
    prompt, _ = fmt.prompt_completion(tok, row, fmt.pick_tool_shape(tok, row))
    return {"now": "2026-11-27T16:30:00", "user": user, "prompt": prompt}


if __name__ == "__main__":
    import json
    tok = tokenizer()
    OUT.write_text(render(tok), encoding="utf-8")
    EXAMPLE.write_text(json.dumps(example(tok), indent=1, ensure_ascii=False) + "\n", encoding="utf-8")
    print("wrote", OUT, OUT.stat().st_size, "bytes and", EXAMPLE)
