#!/usr/bin/env bash
# Headline fine-grained table, robust to a noisy machine: every (problem, style) runs in its
# own JVM, REPS times, interleaved, so a slow minute hits all styles alike. Summarize with
# scripts/headline_summary.py (median of the per-run medians).
# Usage: scripts/run_headline.sh <cores> [reps]
set -euo pipefail
cd "$(dirname "$0")/.."
n=$1; reps=${2:-3}
JAR=fairbench/target/fairbench.jar
OUT=results/fine/headline_${n}cores.csv
STYLES="${STYLES:-SEQUENTIAL SEQUENTIAL_PLAIN TYPICAL_16_THREADS EXPERT_FJ_CUTOFF ASYNCPLUS_PAR_DIRECT ASYNCPLUS_PAR_LAZY ASYNCPLUS_COMPILED ASYNCPLUS_COMPILED_LOCALS ASYNCPLUS_COMPILED_BITS}"
CPUS="0-$((n-1))"
[ -s "$OUT" ] || echo "rep,cores,problem,style,median_ms,min_ms,tasks_created,peak_busy_threads,mean_busy_threads,threads_that_worked,check" > "$OUT"
for r in $(seq 1 "$reps"); do
  for p in fib queens ast sort strassen; do
    for s in $STYLES; do
      taskset -c "$CPUS" java -Xmx8g -XX:ActiveProcessorCount="$n" -Donly=$p -Dstyles=$s \
        -cp "$JAR" io.asyncplus.fair.fine.FineBench 2>/dev/null | grep -v '^cores' | sed "s/^/$r,/" >> "$OUT" || true
    done
  done
done
