#!/usr/bin/env bash
# Runs the core-6 fair benchmarks. CPU problems at each core count (taskset plus
# -XX:ActiveProcessorCount, and the common fork/join pool sized to n so that pool-based
# styles get as many threads as the fixed pools), then the I/O problems at full cores.
# Usage: scripts/run_fair.sh [core counts...]   (default: 1 2 4)
set -euo pipefail
cd "$(dirname "$0")/.."
JAR=fairbench/target/fairbench.jar
OUT=results/fair
mkdir -p "$OUT"
CORES=("${@:-1 2 4}")
MAX=$(nproc)
for n in ${CORES[@]}; do
  styles="CLASSIC,MODERN,REFERENCE,ASYNCPLUS"
  forks=1
  if [ "$n" -eq "$MAX" ]; then styles="SEQUENTIAL,$styles"; forks=2; fi
  taskset -c 0-$((n-1)) java -jar "$JAR" 'io.asyncplus.fair.harness.CpuBench' \
    -p style="$styles" -f "$forks" -jvmArgsAppend "-XX:ActiveProcessorCount=$n -Djava.util.concurrent.ForkJoinPool.common.parallelism=$n" \
    -rf json -rff "$OUT/cpu_${n}cores.json" > "$OUT/cpu_${n}cores.log" 2>&1
done
timeout 3600 java --enable-preview -Xmx6g -cp "$JAR" io.asyncplus.fair.harness.IoBench > "$OUT/io.csv" 2> "$OUT/io.err"
