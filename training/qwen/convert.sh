#!/usr/bin/env bash
# Converts the merged Qwen checkpoint to .litertlm with the recipe Google used for its stock 464 MiB file.
# Runs in the separate `convert` env, with the CPU quota + memory cap + thermal guard from run_cool.sh.
# It needs ~12.4 GB, just over the 12 GB RAM cap, so it may also use up to SWAP (default 8G) of the PC's zram
# (compressed memory): slower, but the RAM cap still protects the desktop.
#
#   training/qwen/convert.sh [merged_dir] [output_dir]
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PREFILL="${PREFILL:-[128,1024]}"   # override to save RAM, e.g. PREFILL='[128]' CACHE=2048
CACHE="${CACHE:-4096}"
MERGED="${1:-$HERE/out/qwen/merged}"
OUT="${2:-$HERE/out/qwen/litertlm}"
PY="$HERE/.venv-convert/bin/python"
[[ -x "$PY" ]] || { echo "convert env missing: see README step 1" >&2; exit 1; }
[[ -f "$MERGED/config.json" ]] || { echo "no merged checkpoint at $MERGED (run qwen.merge first)" >&2; exit 1; }
mkdir -p "$OUT"
cd "$HERE"
exec "$HERE/run_cool.sh" --mem 12G --swap "${SWAP:-8G}" --phase qwen-convert \
  "$PY" -m common.litert_cli export_hf --model="$MERGED" --output_dir="$OUT" \
  --quantization_recipe='"qwen3_5_mixed48_h1024,dynamic_wi8_afp32"' \
  --apply_gpu_composites=True --fuse_qkv=True --bundle_litert_lm=True \
  --prefill_lengths="$PREFILL" --cache_length="$CACHE"
