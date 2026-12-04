#!/usr/bin/env bash
# One command to run every AsyncPlus benchmark on a large machine (for example an AWS
# c7a.48xlarge with 192 cores, an m8i/c8i 2-socket box, or a u7inh with 16 sockets).
#
#   git clone https://github.com/jacobbusiness247-blip/AsynchPlus.git && cd AsynchPlus
#   git checkout feature/fine-grained
#   scripts/cloud_run.sh            # all core counts up to the machine size
#   scripts/cloud_run.sh 8 32 128   # chosen core counts
#
# Needs: Linux, JDK 21+ (java and javac on PATH), Maven 3.9, taskset (util-linux), numactl
# optional. Writes everything under results/cloud-<hostname>-<date>/ ; send that folder back.
set -euo pipefail
cd "$(dirname "$0")/.."
MAX=$(nproc)
if [ $# -gt 0 ]; then CORES="$*"; else
  CORES=""; for c in 1 2 4 8 16 32 64 96 128 192 256 384 512 768 1024 1536 1920; do
    [ "$c" -le "$MAX" ] && CORES="$CORES $c"; done
  [[ " $CORES " == *" $MAX "* ]] || CORES="$CORES $MAX"
fi
OUT="results/cloud-$(hostname -s)-$(date +%Y%m%d-%H%M)"
mkdir -p "$OUT"
{
  echo "date: $(date -u)"; uname -a; java -version 2>&1; lscpu; numactl --hardware 2>/dev/null || true
} > "$OUT/machine.txt"
mvn -q -DskipTests install
HEAP="-Xmx$(( $(free -g | awk '/Mem:/{print $2}') / 2 ))g"
for n in $CORES; do
  echo "== $n cores" | tee -a "$OUT/progress.log"
  rm -f results/fine/fine_${n}cores.csv   # run_fine.sh appends; start clean on this machine
  # 1. fine-grained parallelism: AsyncPlus Par vs sequential, typical 16-thread pool, expert fork/join
  STYLES="SEQUENTIAL SEQUENTIAL_PLAIN TYPICAL_16_THREADS EXPERT_FJ_CUTOFF ASYNCPLUS_PAR_LAZY ASYNCPLUS_PAR_HEARTBEAT ASYNCPLUS_PAR_DIRECT ASYNCPLUS_COMPILED ASYNCPLUS_COMPILED_LOCALS ASYNCPLUS_COMPILED_BITS ASYNCPLUS_PARFJ_LAZY" \
    scripts/run_fine.sh "$n" "$HEAP" -Dasyncplus.pin=true
  mv results/fine/fine_${n}cores.csv "$OUT/"
  # 2. real libraries: gzip, Jackson, JSON tree, spreadsheet, Lucene (inputs scale with the core count)
  scripts/run_showcase.sh "$n" "$HEAP" -DgzipMb=$(( n < 8 ? 128 : 16 * n )) -DjsonRecords=$(( n < 8 ? 400000 : 50000 * n )) -DtreeOrders=$(( n < 8 ? 200000 : 25000 * n )) \
    -DsheetBlocks=$(( n < 8 ? 128 : 32 * n )) -DluceneDocs=$(( n < 8 ? 200000 : 25000 * n )) > /dev/null
  mv results/showcase/showcase_${n}cores.csv "$OUT/"
done
# 3. the core 6 fair benchmarks at full size
scripts/run_fair.sh $CORES || true
cp -r results/fair "$OUT/fair"
echo "done: $OUT" | tee -a "$OUT/progress.log"
