#!/usr/bin/env bash
# Frame deadline and priority: 50,000 agents, low-priority (distant) AI dropped once
# aiBudgetMs of the frame has passed. Every config has the round-2 data changes and a fused frame.
# Usage: scripts/run_game_deadline.sh <cores> [repeats]. Output: results/game/opt/deadline_<cores>cores.csv
set -euo pipefail
cd "$(dirname "$0")/.."
n=$1; reps=${2:-3}
export OUT=results/game/opt/deadline_${n}cores.csv SCENES="${SCENES:-50000:true}"
BASE="-Dsorted=true -DnoAlloc=true -Dsimd=true -DaiBudgetMs=${AI_MS:-10}"
LABEL=a-index-order ENGINES="expert-fused asyncplus-fused" scripts/run_game.sh "$n" "$reps" $BASE
LABEL=b-near-first ENGINES="expert-fused asyncplus-fused" scripts/run_game.sh "$n" "$reps" $BASE -Dpriority=true
LABEL=c-near-first-par-deadline ENGINES="asyncplus-fused" scripts/run_game.sh "$n" "$reps" $BASE -Dpriority=true -DparDeadline=true
