#!/usr/bin/env python3
"""Median over repeats of results/game/opt/opt_<n>cores.csv: the speed-up ladder as Markdown."""
import csv
import statistics
import sys
from collections import defaultdict

path = sys.argv[1] if len(sys.argv) > 1 else "results/game/opt/opt_4cores.csv"
rows = defaultdict(list)
for r in csv.DictReader(open(path)):
    rows[(int(r["agents"]), r["config"], r["engine"])].append(r)
names = {"0-baseline": "baseline (as in the first report)", "2-sorted": "+ data sorted by map area",
         "3-no-alloc": "+ no per-agent allocation", "4-simd": "+ Vector API kernels",
         "1-fused": "+ fused frame (no barriers between systems)",
         "5-scheduler": "+ scheduler settings (deep=auto, shorter idle spin, min split 16)",
         "6-par-grid": "+ parallel grid rebuild and sort (fused)"}
order = ["0-baseline", "2-sorted", "3-no-alloc", "4-simd", "1-fused", "5-scheduler", "6-par-grid"]
for agents in sorted({a for a, _, _ in rows}, reverse=True):
    print(f"\n### {agents:,} agents\n")
    print("| step | engine | runs | mean ms | p99 ms | missed 16 ms (of 600) | busy cores |")
    print("|---|---|---|---|---|---|---|")
    for c in order:
        for (a, cfg, e), rs in sorted(rows.items()):
            if a != agents or cfg != c:
                continue
            med = lambda k: statistics.median(float(r[k]) for r in rs)
            print(f"| {names[c]} | {e} | {len(rs)} | {med('mean_ms'):.1f} | {med('p99_ms'):.1f} | "
                  f"{med('missed_16ms'):.0f} | {med('busy_cores'):.2f} |")
