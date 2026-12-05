#!/usr/bin/env bash
# Math library benchmark (sparse matrix multiply, BigInteger multiply, n!, pi binary splitting).
# Every core count and repeat is its own JVM, and repeats are interleaved across core counts,
# so a slow minute hits every configuration alike.
# Usage: scripts/run_math.sh "<core counts>" [reps]     e.g. scripts/run_math.sh "1 4" 3
# Extra JVM properties go in MATHFLAGS, e.g. MATHFLAGS="-Dmatrices=web-Google.mtx.gz,..."
# Output: results/math/math.csv (rep,cores,bench,input,style,median_ms,min_ms,tasks_created,check)
set -euo pipefail
cd "$(dirname "$0")/.."
cores_list=${1:-"1 4"}; reps=${2:-3}
OUT=results/math; mkdir -p "$OUT"
CSV=$OUT/math.csv
[ -s "$CSV" ] || echo "rep,cores,bench,input,style,median_ms,min_ms,tasks_created,check" > "$CSV"
JAR=mathbench/target/mathbench.jar
MEM=${MEM:-12g}
for r in $(seq 1 "$reps"); do
  for n in $cores_list; do
    echo "rep $r, $n cores" >&2
    taskset -c "0-$((n-1))" java -Xmx$MEM -XX:ActiveProcessorCount=$n -Dwarmup=${WARMUP:-1} -Druns=${RUNS:-3} \
      -Dbits=${BITS:-1048576,4194304,16777216} -Dfact=${FACT:-200000,1000000} -Ddigits=${DIGITS:-1000000,2000000} \
      -Dstyles="${STYLES:-}" ${MATHFLAGS:-} -jar "$JAR" 2> >(grep -v '^Picked up' >&2) \
      | grep -v '^cores' | sed "s/^/$r,/" >> "$CSV" || true
  done
done
