"""LoRA fine-tune of Qwen3.5-0.8B (non-thinking), then see merge.py.

    run_cool.sh --phase qwen-train .venv-train/bin/python -m qwen.train_lora
    ...  -m qwen.train_lora --smoke          # a few steps on the template rows, proves it fits 8 GB

Hybrid GatedDeltaNet model: LoRA is put on every linear projection found by name (attention q/k/v/o, the MLP, and the
linear-attention input/output projections when present); `--targets` overrides.
"""
from __future__ import annotations

import argparse
import json
import random
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))

from common import thermal  # noqa: E402

thermal.limit_threads(8)

import torch  # noqa: E402
from transformers.trainer_utils import get_last_checkpoint  # noqa: E402
from datasets import Dataset  # noqa: E402
from peft import LoraConfig  # noqa: E402
from transformers import AutoModelForCausalLM, AutoTokenizer  # noqa: E402
from trl import SFTConfig, SFTTrainer  # noqa: E402

from qwen import data as D  # noqa: E402
from qwen import fmt  # noqa: E402

MODEL = "Qwen/Qwen3.5-0.8B"


class LeanSFTTrainer(SFTTrainer):
    """SFT loss computed ONLY on the answer tokens. Qwen3.5 has a 248k-token vocabulary: the usual loss builds a
    (tokens x 248k) float32 logits tensor for the whole prompt, which alone is 5 GB for a 2,500-token news article and does not
    fit 8 GB. Here the lm_head runs on the answer positions only (`logits_to_keep`), so a 2,560-token example peaks at ~2.5 GB.
    One example per step (batch 1) so the answer positions are shared; gradient accumulation gives the effective batch."""

    def compute_loss(self, model, inputs, return_outputs=False, num_items_in_batch=None):
        labels = inputs["labels"]
        assert labels.shape[0] == 1, "LeanSFTTrainer needs per_device_train_batch_size=1"
        idx = (labels[0] != -100).nonzero(as_tuple=True)[0]
        idx = idx[idx > 0]
        out = model(input_ids=inputs["input_ids"], attention_mask=inputs.get("attention_mask"), logits_to_keep=idx - 1, use_cache=False)
        loss = torch.nn.functional.cross_entropy(out.logits[0].float(), labels[0, idx])
        return (loss, out) if return_outputs else loss


def linear_names(model) -> list[str]:
    """Leaf names of every nn.Linear in the decoder layers (not the lm_head / embeddings)."""
    names = set()
    for n, m in model.named_modules():
        if isinstance(m, torch.nn.Linear) and ".layers." in n:
            names.add(n.rsplit(".", 1)[-1])
    return sorted(names)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", default=MODEL)
    ap.add_argument("--out", default=str(ROOT / "out" / "qwen" / "lora"))
    ap.add_argument("--epochs", type=float, default=2)
    ap.add_argument("--lr", type=float, default=1e-4)
    ap.add_argument("--rank", type=int, default=16)
    ap.add_argument("--batch", type=int, default=1)
    ap.add_argument("--accum", type=int, default=16)
    ap.add_argument("--max-len", type=int, default=2560)
    ap.add_argument("--max-steps", type=int, default=-1)
    ap.add_argument("--resume", action="store_true", help="continue from the last checkpoint-N in --out (saved every 50 steps)")
    ap.add_argument("--targets", default=None, help="comma separated module names")
    ap.add_argument("--smoke", action="store_true")
    a = ap.parse_args()

    rng = random.Random(3)
    train_rows, eval_rows = D.build(rng, include_examples=a.smoke)
    if a.smoke:
        a.max_steps, a.accum = 6, 2
    if not train_rows:
        sys.exit("no training rows: fill gold/*.jsonl and run qwen.gen_data first (or use --smoke)")
    tok = AutoTokenizer.from_pretrained(a.model)
    pc = [fmt.prompt_completion(tok, r["messages"], rng) for r in train_rows]
    train_ds = Dataset.from_dict({"prompt": [p for p, _ in pc], "completion": [c for _, c in pc]})
    ev = [fmt.prompt_completion(tok, r["messages"], rng, open_think=False) for r in eval_rows[:150]]
    eval_ds = Dataset.from_dict({"prompt": [p for p, _ in ev], "completion": [c for _, c in ev]}) if ev else None
    print(f"train rows {len(train_ds)}, eval rows {len(ev)}")
    print("--- sample prompt+completion ---\n" + pc[0][0][-400:] + "|||" + pc[0][1][:300])

    model = AutoModelForCausalLM.from_pretrained(a.model, dtype=torch.bfloat16, device_map="auto")
    targets = a.targets.split(",") if a.targets else [n for n in linear_names(model) if n not in ("lm_head", "in_proj_a", "in_proj_b")]
    print("LoRA targets:", targets)
    peft_cfg = LoraConfig(r=a.rank, lora_alpha=a.rank * 2, lora_dropout=0.05, target_modules=targets, task_type="CAUSAL_LM")
    out = Path(a.out)
    args = SFTConfig(
        output_dir=str(out), num_train_epochs=a.epochs, max_steps=a.max_steps, per_device_train_batch_size=a.batch,
        per_device_eval_batch_size=a.batch, gradient_accumulation_steps=a.accum, learning_rate=a.lr, lr_scheduler_type="cosine",
        warmup_steps=10, logging_steps=5 if a.smoke else 10, eval_strategy="no",  # evaluated afterwards with qwen.eval (format + grounding checks)
        save_strategy="no" if a.smoke else "steps", save_steps=50, save_total_limit=2, max_length=a.max_len, gradient_checkpointing=True,
        packing=False, optim="adamw_torch_fused", bf16=True, completion_only_loss=True, dataloader_num_workers=2, report_to="none",
        gradient_checkpointing_kwargs={"use_reentrant": False},
    )
    trainer = LeanSFTTrainer(model=model, args=args, train_dataset=train_ds, eval_dataset=eval_ds, processing_class=tok,
                         peft_config=peft_cfg, callbacks=[thermal.ThermalCallback("qwen-train")])
    torch.cuda.reset_peak_memory_stats()
    last = get_last_checkpoint(str(out)) if a.resume and out.exists() else None
    if last:
        print("resuming from", last)
    trainer.train(resume_from_checkpoint=last)
    trainer.save_model(str(out))
    tok.save_pretrained(str(out))
    stats = {"peak_vram_gb": round(torch.cuda.max_memory_allocated() / 1e9, 2), "peak_reserved_gb": round(torch.cuda.max_memory_reserved() / 1e9, 2),
             "steps": trainer.state.global_step, "log": trainer.state.log_history[-4:], "targets": targets}
    out.parent.mkdir(parents=True, exist_ok=True)
    (out.parent / "train_stats.json").write_text(json.dumps(stats, indent=1, default=str))
    print("saved adapter to", out, "| peak VRAM allocated GB", stats["peak_vram_gb"], "reserved", stats["peak_reserved_gb"])


if __name__ == "__main__":
    main()
