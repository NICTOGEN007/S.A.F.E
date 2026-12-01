#!/usr/bin/env bash
# Runs any command gently: CPU quota 800% (8 of 20 threads), nice 10, an optional memory cap, and a thermal guard that
# freezes the whole job (SIGSTOP) when the GPU reaches 80 C or the CPU averages 85 C over 5 s (THERMAL_CPU_WINDOW) and
# thaws it (SIGCONT) at 70 C / 75 C.
#
#   training/run_cool.sh [--mem 12G] [--swap 0] [--phase NAME] <command...>
#
# The guard always sends SIGCONT before it exits, and exits when the job ends.
set -u
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
MEM="12G"
SWAP="0"                                 # swap (zram) the job may use on top of MEM; 0 = none
PHASE="${THERMAL_PHASE:-job}"
while [[ $# -gt 0 ]]; do
  case "$1" in
    --mem) MEM="$2"; shift 2 ;;
    --swap) SWAP="$2"; shift 2 ;;
    --phase) PHASE="$2"; shift 2 ;;
    --) shift; break ;;
    *) break ;;
  esac
done
[[ $# -gt 0 ]] || { echo "usage: run_cool.sh [--mem 12G] [--swap 0] [--phase NAME] <command...>" >&2; exit 2; }
export THERMAL_PHASE="$PHASE"
PY="$HERE/.venv-train/bin/python"; [[ -x "$PY" ]] || PY=python3

set -m                                   # the job becomes its own process group, so the guard can stop all of it
systemd-run --user --scope --quiet -p CPUQuota=800% -p MemoryMax="$MEM" -p MemorySwapMax="$SWAP" \
  nice -n 10 "$@" &
JOB=$!
(cd "$HERE" && exec "$PY" -m common.thermal guard --pgid "$JOB" --phase "$PHASE") &
GUARD=$!

cleanup() {
  kill -CONT -- "-$JOB" 2>/dev/null          # never leave the job frozen
  kill -TERM "$GUARD" 2>/dev/null
  wait "$GUARD" 2>/dev/null
}
trap 'cleanup; kill -TERM -- "-$JOB" 2>/dev/null; exit 130' INT TERM
# `wait` also returns when the job is merely stopped by the guard, so poll until it really ends
while kill -0 "$JOB" 2>/dev/null; do sleep 1; done
wait "$JOB"; STATUS=$?
cleanup
exit "$STATUS"
