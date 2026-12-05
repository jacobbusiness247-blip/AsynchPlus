#!/usr/bin/env bash
# Before/after check of the five library speed fixes on one machine. Every run is its own JVM,
# base and new interleaved, so a slow minute hits both alike.
# Usage: BASE=<checkout of the old branch, built> scripts/run_speedfixes.sh <cores> [reps]
# VARIANTS="name1=flags1;name2=flags2" also runs the new code with each set of JVM flags
# (fine-grained and game only), labelled new-<name>.
# Output: results/speedfixes/{fine,expr,game,bank}_<cores>cores.csv
set -euo pipefail
cd "$(dirname "$0")/.."
n=$1; reps=${2:-3}
BASE=${BASE:?set BASE to a built checkout of the base branch}
OUT=results/speedfixes; mkdir -p "$OUT"
CPUS="0-$((n-1))"
JVM="-Xmx6g -XX:ActiveProcessorCount=$n"
FINE=$OUT/fine_${n}cores.csv; EXPR=$OUT/expr_${n}cores.csv; GAME=$OUT/game_${n}cores.csv; BANK=$OUT/bank_${n}cores.csv
[ -s "$FINE" ] || echo "version,rep,cores,problem,style,median_ms,min_ms,tasks_created,peak_busy_threads,mean_busy_threads,threads_that_worked,check" > "$FINE"
[ -s "$EXPR" ] || echo "version,rep,cores,problem,median_ms,min_ms" > "$EXPR"
[ -s "$GAME" ] || echo "version,repeat,engine,cores,agents,budget,sorted,noalloc,simd,mean_ms,p50_ms,p95_ms,p99_ms,max_ms,missed_16ms,frames,busy_cores,shed_pct_of_low_priority,checksum" > "$GAME"
[ -s "$BANK" ] || echo "version,rep,variant,ms_per_run,error" > "$BANK"
fine() { # version jar-dir extra-flags
  for p in fib queens ast; do
    for s in ASYNCPLUS_COMPILED ASYNCPLUS_PAR_DIRECT ASYNCPLUS_EXPR_SCALED; do
      taskset -c "$CPUS" java $JVM $3 -Donly=$p -Dstyles=$s -cp "$2/fairbench/target/fairbench.jar" \
        io.asyncplus.fair.fine.FineBench 2>/dev/null | grep -v '^cores' | sed "s/^/$1,$r,/" >> "$FINE" || true
    done
  done
}
expr() { # version jar-dir extra-flags
  taskset -c "$CPUS" java $JVM $3 -cp "$2/fairbench/target/fairbench.jar" scripts/bench/ExprBench.java "$1" 2>/dev/null \
    | sed "s/^$1,/$1,$r,/" >> "$EXPR" || true
}
game() { # version jar-dir
  for e in asyncplus expert; do
    line=$(taskset -c "$CPUS" java $JVM ${GAMEFLAGS:-} --add-modules jdk.incubator.vector -Dengine=$e -Dcores=$n -Dagents=50000 \
      -Dframes=600 -jar "$2/gamebench/target/gamebench.jar" 2>/dev/null | grep -v '^engine' || true)
    [ -n "$line" ] && echo "$1,$r,$line" >> "$GAME"
  done
}
bank() { # version jar-dir
  for v in ASYNCPLUS_LIMITER ASYNCPLUS_ATOMIC ASYNCPLUS_PARFOR; do
    taskset -c "$CPUS" java -jar "$2/fairbench/target/fairbench.jar" 'io.asyncplus.fair.harness.SharedStateBench' \
      -p variant=$v -f 1 -wi 3 -i 5 -jvmArgsAppend "-XX:ActiveProcessorCount=$n" 2>/dev/null \
      | awk -v ver="$1" -v r="$r" -v v="$v" '/^SharedStateBench.bank/ {print ver "," r "," v "," $(NF-3) "," $(NF-1)}' >> "$BANK" || true
  done
}
for r in $(seq 1 "$reps"); do
  fine base "$BASE" ""
  fine base-direct "$BASE" "-Dasyncplus.exprDirect=true"
  fine new . ""
  [ -n "${FINE_GAME_ONLY:-}" ] || { expr base "$BASE" ""; expr base-direct "$BASE" "-Dasyncplus.exprDirect=true"; expr new . ""; }
  game base "$BASE"; game new .
  if [ -n "${VARIANTS:-}" ]; then
    IFS=';' read -ra VS <<< "$VARIANTS"
    for v in "${VS[@]}"; do
      fine "new-${v%%=*}" . "${v#*=}"; GAMEFLAGS="${v#*=}" game "new-${v%%=*}" .
    done
  fi
  [ -n "${FINE_GAME_ONLY:-}" ] || { bank base "$BASE"; bank new .; }
done
