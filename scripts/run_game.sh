#!/usr/bin/env bash
# Game-engine frame benchmark (gamebench). Every (scene, engine, repeat) runs in its own JVM,
# pinned to the first <cores> CPUs. Usage: scripts/run_game.sh <cores> [repeats] [extra java flags...]
# Scenes: SCENES="50000:false 50000:true 20000:false" (agents:budget). Output: results/game/game_<cores>cores.csv
# OUT=<file> writes elsewhere; LABEL=<text> adds a first column naming the configuration.
set -euo pipefail
cd "$(dirname "$0")/.."
n=$1; shift || true
reps=${1:-3}; shift || true
JAR=gamebench/target/gamebench.jar
OUT=${OUT:-results/game/game_${n}cores.csv}
LABEL=${LABEL:-}
mkdir -p "$(dirname "$OUT")"
ENGINES="${ENGINES:-typical expert artemis artemis-asyncplus asyncplus}"
SCENES="${SCENES:-50000:false 50000:true 20000:false}"
FRAMES="${FRAMES:-600}"
CPUS="0-$((n-1))"
if ! taskset -c "$CPUS" true 2>/dev/null; then CPUS=$(cat /sys/fs/cgroup/cpuset.cpus.effective 2>/dev/null || echo "0-$((n-1))"); fi
[ -s "$OUT" ] || echo "${LABEL:+config,}repeat,engine,cores,agents,budget,sorted,noalloc,simd,mean_ms,p50_ms,p95_ms,p99_ms,max_ms,missed_16ms,frames,busy_cores,shed_pct_of_low_priority,checksum" > "$OUT"
for r in $(seq 1 "$reps"); do
  for scene in $SCENES; do
    agents=${scene%%:*}; budget=${scene##*:}
    for e in $ENGINES; do
      line=$(taskset -c "$CPUS" java -Xmx6g --add-modules jdk.incubator.vector -XX:ActiveProcessorCount="$n" "$@" -Dengine="$e" -Dcores="$n" \
        -Dagents="$agents" -Dbudget="$budget" -Dframes="$FRAMES" -jar "$JAR" 2>/dev/null | grep -v '^engine' || true)
      [ -n "$line" ] && echo "${LABEL:+$LABEL,}$r,$line" >> "$OUT"
    done
  done
done
