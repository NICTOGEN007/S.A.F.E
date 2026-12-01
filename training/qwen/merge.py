"""Merges the LoRA adapter into the base weights and saves a full Hugging Face checkpoint (input for the converter).

    .venv-train/bin/python -m qwen.merge [--adapter out/qwen/lora] [--out out/qwen/merged]
"""
from __future__ import annotations

import argparse
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

import torch  # noqa: E402
from peft import PeftModel  # noqa: E402
from transformers import AutoModelForCausalLM, AutoTokenizer  # noqa: E402

MODEL = "Qwen/Qwen3.5-0.8B"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--base", default=MODEL)
    ap.add_argument("--adapter", default=str(ROOT / "out" / "qwen" / "lora"))
    ap.add_argument("--out", default=str(ROOT / "out" / "qwen" / "merged"))
    a = ap.parse_args()
    # merge on the CPU in bf16: no GPU memory needed, and merging is a one-off matrix add
    model = AutoModelForCausalLM.from_pretrained(a.base, dtype=torch.bfloat16, device_map="cpu")
    model = PeftModel.from_pretrained(model, a.adapter)
    model = model.merge_and_unload()
    Path(a.out).mkdir(parents=True, exist_ok=True)
    model.save_pretrained(a.out, safe_serialization=True)
    AutoTokenizer.from_pretrained(a.adapter if (Path(a.adapter) / "tokenizer_config.json").exists() else a.base).save_pretrained(a.out)
    print("merged checkpoint saved to", a.out)


if __name__ == "__main__":
    main()
