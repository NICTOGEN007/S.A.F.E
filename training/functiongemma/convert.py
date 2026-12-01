"""Converts the fine-tuned FunctionGemma checkpoint to a .litertlm (dynamic int8) with litert-torch, following Google's
notebook: function_gemma metadata, stop tokens <end_of_turn> and <start_function_response>, prefill 256, KV cache 1024.

Run in the CONVERT env, under a memory cap and thermal guard:

    ./run_cool.sh --mem 12G --phase fg-convert .venv-convert/bin/python -m functiongemma.convert
"""
from __future__ import annotations

import argparse
import os
import shutil
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]

METADATA = r"""start_token: {
    token_ids: {
        ids: [ 2 ]
    }
}
stop_tokens: {
    token_str: "<end_of_turn>"
}
stop_tokens: {
    token_str: "<start_function_response>"
}
llm_model_type: {
    function_gemma: {}
}
"""


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--checkpoint", default=str(ROOT / "out" / "functiongemma" / "checkpoint"))
    ap.add_argument("--out", default=str(ROOT / "out" / "functiongemma" / "litertlm"))
    ap.add_argument("--prefix", default="safe-actions")
    ap.add_argument("--prefill", type=int, default=256)
    ap.add_argument("--kv", type=int, default=1024)
    ap.add_argument("--base", default="google/functiongemma-270m-it")
    a = ap.parse_args()

    sys.path.insert(0, str(ROOT))
    from common import litert_shim
    litert_shim.install()   # litert-torch nightly wants tensorflow's flatbuffer schema; see common/litert_shim.py
    from litert_torch.generative.examples.gemma3 import gemma3
    from litert_torch.generative.layers import kv_cache
    from litert_torch.generative.utilities import converter
    from litert_torch.generative.utilities.export_config import ExportConfig

    ckpt = Path(a.checkpoint)
    out = Path(a.out)
    out.mkdir(parents=True, exist_ok=True)
    tok_model = ckpt / "tokenizer.model"
    if not tok_model.exists():  # the vocabulary is unchanged by fine-tuning: take the base model's SentencePiece file
        from huggingface_hub import hf_hub_download
        shutil.copy(hf_hub_download(a.base, "tokenizer.model"), tok_model)
    meta = out / "base_llm_metadata.textproto"
    meta.write_text(METADATA)

    model = gemma3.build_model_270m(str(ckpt))
    export_config = ExportConfig()
    export_config.kvcache_layout = kv_cache.KV_LAYOUT_TRANSPOSED
    export_config.mask_as_input = True
    converter.convert_to_litert(
        model, output_path=str(out), output_name_prefix=a.prefix, prefill_seq_len=a.prefill, kv_cache_max_len=a.kv,
        quantize="dynamic_int8", export_config=export_config, tokenizer_model_path=str(tok_model),
        base_llm_metadata_path=str(meta), output_format="litertlm",
    )
    for f in sorted(out.glob("*.litertlm")):
        print(f"built {f} ({f.stat().st_size / 1e6:.0f} MB)")


if __name__ == "__main__":
    main()
