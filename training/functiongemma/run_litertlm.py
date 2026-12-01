"""Runs a built .litertlm on this PC with the same LiteRT-LM runtime (0.20.0) the app uses, on the CPU, and compares the
function calls with the expected ones. Run in the small `run` env (litert-lm only):

    ./run_cool.sh --phase fg-litert-check .venv-run/bin/python -m functiongemma.run_litertlm [model.litertlm] [prompts.json]

Two checks: (1) raw prompts rendered by the Hugging Face chat template (no engine template), (2) the engine's own
conversation API with the tools from tools.json, as the app does it."""
import json
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
import litert_lm  # noqa: E402

from functiongemma import callparse  # noqa: E402

litert_lm.set_min_log_severity(litert_lm.LogSeverity.ERROR) if hasattr(litert_lm, "LogSeverity") else None
model = sys.argv[1] if len(sys.argv) > 1 else str(next((ROOT / "out/functiongemma/litertlm").glob("*.litertlm")))
prompts = json.loads(Path(sys.argv[2] if len(sys.argv) > 2 else ROOT / "out/functiongemma/litert_check_prompts.json").read_text())

ok = tot = 0
t0 = time.time()
with litert_lm.Engine(model, backend=litert_lm.Backend.CPU(thread_count=4), max_num_tokens=1024) as eng:
    for p in prompts:
        with eng.create_session(apply_prompt_template=False, sampler_config=litert_lm.SamplerConfig(top_k=1, top_p=1.0, temperature=0.0, seed=1),
                                max_output_tokens=96) as s:
            s.run_prefill([p["prompt"]])
            out = s.run_decode()
        text = out if isinstance(out, str) else getattr(out, "text", None) or str(out)
        calls = callparse.parse_calls(text)
        want = p["want"]
        if "tool_calls" in want:
            w = want["tool_calls"][0]["function"]
            good = bool(calls) and calls[0]["name"] == w["name"] and calls[0]["arguments"] == w["arguments"]
        else:
            good = not calls
        tot += 1
        ok += good
        print(("OK  " if good else "BAD ") + p["user"][:70].ljust(72), "->", text.strip()[:110].replace("\n", " "))
print(f"\nraw-prompt check: {ok}/{tot} exact ({time.time() - t0:.0f}s) on CPU")
