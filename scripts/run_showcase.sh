#!/usr/bin/env bash
# Real-library showcase (gzip with JDK zlib, Jackson, spreadsheet recalculation, Lucene).
# Each section runs in its own JVM. Usage: scripts/run_showcase.sh <cores> [java flags...]
# Output: results/showcase/showcase_<cores>cores.csv
set -euo pipefail
cd "$(dirname "$0")/.."
n=$1; shift || true
OUT=results/showcase/showcase_${n}cores.csv
mkdir -p results/showcase
CPUS="0-$((n-1))"
echo "cores,problem,style,median_ms,min_ms,peak_busy_threads,mean_busy_threads,threads_that_worked,check,notes" > "$OUT"
for s in gzip json tree sheet lucene; do
  taskset -c "$CPUS" java -Xmx12g -XX:ActiveProcessorCount="$n" --add-modules jdk.incubator.vector "$@" \
    -cp showcase/target/showcase.jar io.asyncplus.showcase.Showcase $s 2>/dev/null | grep -v '^cores' >> "$OUT" || true
done
cat "$OUT"
