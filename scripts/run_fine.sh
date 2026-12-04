#!/usr/bin/env bash
# Fine-grained parallelism benchmark. Every (problem, style) runs in its own JVM, so the JIT
# profile of one style cannot slow down another (running all styles in one JVM made later
# styles up to 2x slower). Usage: scripts/run_fine.sh <cores> [extra java flags...]
# Output: results/fine/fine_<cores>cores.csv
set -euo pipefail
cd "$(dirname "$0")/.."
n=$1; shift || true
JAR=fairbench/target/fairbench.jar
OUT=results/fine/fine_${n}cores.csv
mkdir -p results/fine
STYLES="${STYLES:-SEQUENTIAL SEQUENTIAL_PLAIN TYPICAL_PARALLEL_STREAM TYPICAL_16_THREADS EXPERT_FJ_CUTOFF FJ_NO_CUTOFF ASYNCPLUS_PAR_NONE ASYNCPLUS_PAR_LAZY ASYNCPLUS_PAR_HEARTBEAT ASYNCPLUS_PAR_EAGER ASYNCPLUS_PARFJ_LAZY ASYNCPLUS_PAR_DIRECT ASYNCPLUS_COMPILED ASYNCPLUS_COMPILED_LOCALS ASYNCPLUS_COMPILED_BITS ASYNCPLUS_EXPR_SCALED}"
CPUS="0-$((n-1))"
if ! taskset -c "$CPUS" true 2>/dev/null; then CPUS=$(cat /sys/fs/cgroup/cpuset.cpus.effective 2>/dev/null || echo "0-$((n-1))"); fi
[ -s "$OUT" ] || echo "cores,problem,style,median_ms,min_ms,tasks_created,peak_busy_threads,mean_busy_threads,threads_that_worked,check" > "$OUT"
for p in fib queens ast sort strassen; do
  for s in $STYLES; do
    taskset -c "$CPUS" java -Xmx8g -XX:ActiveProcessorCount="$n" "$@" -Donly=$p -Dstyles=$s \
      -cp "$JAR" io.asyncplus.fair.fine.FineBench 2>/dev/null | grep -v '^cores' >> "$OUT" || true
  done
done
