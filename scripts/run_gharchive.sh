#!/usr/bin/env bash
# JSON tree fingerprint on real GH Archive data (https://www.gharchive.org), same data at each
# core count. Usage: scripts/run_gharchive.sh "<date>" "<first hour>" "<last hour>" <cores...>
# e.g. scripts/run_gharchive.sh 2026-12-02 12 15 1 4 16 32
# Output: results/gharchive/gharchive_<cores>cores.csv and skew.txt
set -euo pipefail
cd "$(dirname "$0")/.."
DAY=$1; H0=$2; H1=$3; shift 3
DIR=results/gharchive/data; mkdir -p "$DIR"
for h in $(seq "$H0" "$H1"); do
  f="$DIR/$DAY-$h.json.gz"
  [ -s "$f" ] || curl -fsSL --retry 3 -o "$f" "https://data.gharchive.org/$DAY-$h.json.gz" || { echo "missing hour $h"; rm -f "$f"; }
done
ls -la "$DIR"
HEAP="-Xmx$(( $(free -g | awk '/Mem:/{print $2}') * 3 / 4 ))g"
for n in "$@"; do
  OUT=results/gharchive/gharchive_${n}cores.csv
  echo "cores,problem,style,median_ms,min_ms,peak_busy_threads,mean_busy_threads,threads_that_worked,check,notes" > "$OUT"
  taskset -c "0-$((n-1))" java "$HEAP" -XX:ActiveProcessorCount="$n" -DghDir="$DIR" -DghStats=results/gharchive/skew.txt \
    -cp showcase/target/showcase.jar io.asyncplus.showcase.Showcase gharchive | grep -v '^cores' >> "$OUT" || true
  cat "$OUT"
done
cat results/gharchive/skew.txt
