"""Full fine-tune of FunctionGemma 270M (Google's recipe: TRL SFTTrainer, prompt-completion, completion_only_loss, bf16,
adamw_torch_fused, gradient checkpointing). Batch 4 x gradient accumulation 8 as in the notebook fits 8 GB easily; it is kept
moderate on purpose (laptop heat): 8 CPU threads, 2 dataloader workers, thermal pauses.

    run_cool.sh --phase fg-train .venv-train/bin/python -m functiongemma.train
"""
from __future__ import annotations

import argparse
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

from common import thermal  # noqa: E402

thermal.limit_threads(8)

import torch  # noqa: E402
from transformers.trainer_utils import get_last_checkpoint  # noqa: E402
from datasets import Dataset  # noqa: E402
from transformers import AutoModelForCausalLM, AutoTokenizer  # noqa: E402
from trl import SFTConfig, SFTTrainer  # noqa: E402

from functiongemma import fmt  # noqa: E402

MODEL = "google/functiongemma-270m-it"


def load_rows(p):
    return [json.loads(l) for l in Path(p).read_text(encoding="utf-8").splitlines() if l.strip()]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--data", default=str(ROOT / "data" / "functiongemma"))
    ap.add_argument("--out", default=str(ROOT / "out" / "functiongemma" / "checkpoint"))
    ap.add_argument("--model", default=MODEL)
    ap.add_argument("--epochs", type=float, default=3)
    ap.add_argument("--lr", type=float, default=3e-5)
    ap.add_argument("--batch", type=int, default=4)
    ap.add_argument("--accum", type=int, default=8)
    ap.add_argument("--max-steps", type=int, default=-1)
    ap.add_argument("--resume", action="store_true", help="continue from the last checkpoint-N in --out (saved every 50 steps)")
    a = ap.parse_args()

    tok = AutoTokenizer.from_pretrained(a.model)
    train_rows = load_rows(Path(a.data) / "train.jsonl")
    eval_rows = load_rows(Path(a.data) / "eval.jsonl")
    shape = fmt.pick_tool_shape(tok, train_rows[0])
    print(fmt.describe_template(tok, train_rows[0], shape))
    out = Path(a.out)
    out.mkdir(parents=True, exist_ok=True)
    (out.parent / "prompt_check.txt").write_text(fmt.describe_template(tok, train_rows[0], shape) +
                                                  "\n=== a negative example ===\n" +
                                                  fmt.describe_template(tok, next(r for r in train_rows if r["meta"]["tool"] is None), shape))

    def conv(rows):
        pc = [fmt.prompt_completion(tok, r, shape) for r in rows]
        return Dataset.from_dict({"prompt": [p for p, _ in pc], "completion": [c for _, c in pc]})

    train_ds, eval_ds = conv(train_rows), conv(eval_rows[:300])
    longest = max(len(tok(p + c, add_special_tokens=False)["input_ids"]) for p, c in zip(train_ds["prompt"][:400], train_ds["completion"][:400]))
    max_len = longest + 100
    print(f"longest sampled example: {longest} tokens; max_length={max_len}")

    model = AutoModelForCausalLM.from_pretrained(a.model, device_map="auto", dtype=torch.bfloat16, attn_implementation="eager")
    model.config.pad_token_id = tok.pad_token_id

    args = SFTConfig(
        output_dir=str(out), num_train_epochs=a.epochs, max_steps=a.max_steps,
        per_device_train_batch_size=a.batch, per_device_eval_batch_size=a.batch, gradient_accumulation_steps=a.accum,
        logging_strategy="steps", logging_steps=10, eval_strategy="steps", eval_steps=50, save_strategy="steps",
        save_steps=50, save_total_limit=2, learning_rate=a.lr, lr_scheduler_type="cosine", warmup_steps=15, max_length=max_len,
        gradient_checkpointing=True, packing=False, optim="adamw_torch_fused", bf16=True, completion_only_loss=True,
        dataloader_num_workers=2, report_to="none",
    )
    trainer = SFTTrainer(model=model, args=args, train_dataset=train_ds, eval_dataset=eval_ds, processing_class=tok,
                         callbacks=[thermal.ThermalCallback("fg-train")])
    last = get_last_checkpoint(str(out)) if a.resume and out.exists() else None
    if last:
        print("resuming from", last)
    trainer.train(resume_from_checkpoint=last)
    trainer.save_model(str(out))
    tok.save_pretrained(str(out))
    stats = {"peak_vram_gb": round(torch.cuda.max_memory_allocated() / 1e9, 2), "log": trainer.state.log_history[-6:]}
    (out.parent / "train_stats.json").write_text(json.dumps(stats, indent=1, default=str))
    print("saved to", out, "| peak VRAM GB", stats["peak_vram_gb"])


if __name__ == "__main__":
    main()
