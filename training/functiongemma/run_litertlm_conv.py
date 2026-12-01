"""Second end-to-end check: the engine's OWN chat template + tool parser, as the app uses it. Tools come straight from tools.json
(flat, lowercase types) and the system text is exactly Prompts.action(now). Run in the `run` env."""
import json
import sys
from datetime import datetime
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))
import litert_lm  # noqa: E402

from common import kt_prompts  # noqa: E402
from common.tools import load_tools  # noqa: E402


class DeclTool(litert_lm.Tool):
    def __init__(self, decl):
        self.decl = decl

    def get_tool_description(self):
        return {"type": "function", "function": self.decl}  # the OpenAI-style wrapper the runtime expects

    def execute(self, param):
        return "ok"


model = str(next((ROOT / "out/functiongemma/litertlm").glob("*.litertlm")))
tools = [DeclTool(t) for t in load_tools()]
sysmsg = kt_prompts.action_system(datetime(2026, 11, 27, 16, 30, 0))
tests = ["remind me to call mum at 6pm tomorrow", "torch on", "remind me every monday and thursday at 7:30am to take vitamins",
         "open tech news", "tell me a joke", "lock the app", "save a note that the wifi password is on the fridge"]
with litert_lm.Engine(model, backend=litert_lm.Backend.CPU(thread_count=4), max_num_tokens=1024) as eng:
    for t in tests:
        with eng.create_conversation(tools=tools, automatic_tool_calling=False, system_message=sysmsg,
                                     sampler_config=litert_lm.SamplerConfig(top_k=1, top_p=1.0, temperature=0.0, seed=1),
                                     max_output_tokens=96) as c:
            r = c.send_message(t)
            print(repr(t), "->", json.dumps(r, default=str)[:300])
