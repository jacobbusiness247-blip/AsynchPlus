#!/usr/bin/env bash
# The speed-up ladder for the game benchmark: each change added on top of the previous one, the
# shared ones (2-4) applied to the expert job system too. Usage: scripts/run_game_opt.sh <cores> [repeats]
# Output: results/game/opt/opt_<cores>cores.csv
set -euo pipefail
cd "$(dirname "$0")/.."
n=$1; reps=${2:-3}
export OUT=results/game/opt/opt_${n}cores.csv SCENES="${SCENES:-50000:false 20000:false}"
SCHED="-Dasyncplus.deep=auto -Dasyncplus.spins=50 -Dasyncplus.yields=20 -Dasyncplus.minSplit=16"
LABEL=0-baseline ENGINES="expert asyncplus" scripts/run_game.sh "$n" "$reps"
LABEL=2-sorted ENGINES="expert asyncplus" scripts/run_game.sh "$n" "$reps" -Dsorted=true
LABEL=3-no-alloc ENGINES="expert asyncplus" scripts/run_game.sh "$n" "$reps" -Dsorted=true -DnoAlloc=true
LABEL=4-simd ENGINES="expert asyncplus" scripts/run_game.sh "$n" "$reps" -Dsorted=true -DnoAlloc=true -Dsimd=true
LABEL=1-fused ENGINES="expert-fused asyncplus-fused" scripts/run_game.sh "$n" "$reps" -Dsorted=true -DnoAlloc=true -Dsimd=true
LABEL=5-scheduler ENGINES="asyncplus asyncplus-fused" scripts/run_game.sh "$n" "$reps" -Dsorted=true -DnoAlloc=true -Dsimd=true $SCHED
# 6: the grid rebuild and the sort run on each engine's own workers (scheduler settings kept for AsyncPlus)
LABEL=6-par-grid ENGINES="expert-fused" scripts/run_game.sh "$n" "$reps" -Dsorted=true -DnoAlloc=true -Dsimd=true -DparGrid=true
LABEL=6-par-grid ENGINES="asyncplus-fused" scripts/run_game.sh "$n" "$reps" -Dsorted=true -DnoAlloc=true -Dsimd=true -DparGrid=true $SCHED
