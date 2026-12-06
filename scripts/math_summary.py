#!/usr/bin/env python3
"""Summarise results/math/math.csv: median over repeats of each run's median time, as markdown tables.

Usage: python3 scripts/math_summary.py [results/math/math.csv]
"""
import csv
import statistics
import sys
from collections import defaultdict

path = sys.argv[1] if len(sys.argv) > 1 else "results/math/math.csv"
times = defaultdict(list)
checks = defaultdict(set)
tasks = defaultdict(list)
order = []
for row in csv.DictReader(open(path)):
    key = (row["bench"], row["input"], row["style"], int(row["cores"]))
    if key[:3] not in order:
        order.append(key[:3])
    times[key].append(float(row["median_ms"]))
    checks[key[:3]].add(row["check"])
    if row["tasks_created"]:
        tasks[key].append(int(row["tasks_created"]))

cores = sorted({k[3] for k in times})
med = {k: statistics.median(v) for k, v in times.items()}

def fmt(x):
    return f"{x:,.0f}" if x >= 100 else f"{x:,.1f}"

benches = []
for b, i, s in order:
    if (b, i) not in benches:
        benches.append((b, i))

top = max(cores)
print(f"Times in ms, median of the repeats (each repeat is itself the median of its timed runs).")
print(f"Ratios at {top} cores: the style's time divided by AsyncPlus's, so above 1 means AsyncPlus is faster.\n")
for b, i in benches:
    styles = [s for bb, ii, s in order if (bb, ii) == (b, i)]
    print(f"### {b}, {i}\n")
    print("| style | " + " | ".join(f"{c} cores" for c in cores) + f" | vs AsyncPlus at {top} | check |")
    print("|---|" + "---|" * (len(cores) + 2))
    ap = med.get((b, i, "ASYNCPLUS", top))
    for s in styles:
        cells = [fmt(med[(b, i, s, c)]) if (b, i, s, c) in med else "" for c in cores]
        t = med.get((b, i, s, top))
        ratio = f"{t / ap:.2f}x" if ap and t and s != "ASYNCPLUS" else ""
        name = f"**{s}**" if s == "ASYNCPLUS" else s
        print(f"| {name} | " + " | ".join(cells) + f" | {ratio} | {'/'.join(sorted(checks[(b, i, s)]))} |")
    print()
