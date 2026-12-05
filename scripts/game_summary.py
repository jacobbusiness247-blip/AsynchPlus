#!/usr/bin/env python3
"""Median over repeats of results/game/game_<n>cores.csv, as a Markdown table per scene."""
import csv
import statistics
import sys
from collections import defaultdict
from pathlib import Path

files = sorted(Path(sys.argv[1] if len(sys.argv) > 1 else "results/game").glob("game_*cores.csv"),
               key=lambda p: int(p.stem.split("_")[1].replace("cores", "")))
rows = defaultdict(list)
for f in files:
    for r in csv.DictReader(open(f)):
        rows[(int(r["agents"]), r["budget"], int(r["cores"]), r["engine"])].append(r)
order = ["sequential", "typical-fixed-regions", "expert-jobsystem", "artemis", "artemis-asyncplus", "asyncplus"]
scenes = sorted({(a, b) for a, b, _, _ in rows}, key=lambda s: (s[0], s[1]))
for agents, budget in scenes:
    print(f"\n### {agents:,} agents, low-priority AI budget {'on (shed after 10 ms)' if budget == 'true' else 'off'}\n")
    print("| cores | engine | runs | mean ms | p99 ms | missed 16 ms frames (of 600) | busy cores |"
          + (" low-priority AI shed |" if budget == "true" else ""))
    print("|---|---|---|---|---|---|---|" + ("---|" if budget == "true" else ""))
    for cores in sorted({c for a, b, c, _ in rows if (a, b) == (agents, budget)}):
        for e in order:
            rs = rows.get((agents, budget, cores, e))
            if not rs:
                continue
            med = lambda k: statistics.median(float(r[k]) for r in rs)
            line = (f"| {cores} | {e} | {len(rs)} | {med('mean_ms'):.1f} | {med('p99_ms'):.1f} | "
                    f"{med('missed_16ms'):.0f} | {med('busy_cores'):.2f} |")
            if budget == "true":
                line += f" {med('shed_pct_of_low_priority'):.0f}% |"
            print(line)
