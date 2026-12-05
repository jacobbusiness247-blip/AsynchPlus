#!/usr/bin/env python3
"""Median-of-repeats tables for scripts/run_speedfixes.sh. Usage: speedfixes_summary.py <cores>"""
import csv, statistics as st, collections, sys
n = sys.argv[1] if len(sys.argv) > 1 else "4"
D = f"results/speedfixes"

def table(path, key, val, versions):
    d = collections.defaultdict(list)
    for r in csv.DictReader(open(path)):
        d[(key(r), r["version"])].append(float(r[val]))
    keys = sorted({k for k, _ in d})
    print("| " + " | ".join(["case"] + versions + ["new vs base"]) + " |")
    print("|" + "---|" * (len(versions) + 2))
    for k in keys:
        cells = [f"{st.median(d[(k, v)]):.1f}" if (k, v) in d else "" for v in versions]
        ratio = ""
        if (k, "base") in d and (k, "new") in d:
            ratio = f"{st.median(d[(k, 'base')]) / st.median(d[(k, 'new')]):.2f}x"
        print(f"| {k} | " + " | ".join(cells) + f" | {ratio} |")
    print()

print("Fine-grained (ms, median of repeats; ratio > 1 means new is faster)\n")
table(f"{D}/fine_{n}cores.csv", lambda r: f"{r['problem']} {r['style']}", "median_ms", ["base", "base-direct", "new"])
print("Expression layer, ExprBench (ms)\n")
table(f"{D}/expr_{n}cores.csv", lambda r: r["problem"], "median_ms", ["base", "base-direct", "new"])
print("Game frame, 50,000 agents (ms per frame; busy cores)\n")
for col in ["mean_ms", "p99_ms", "busy_cores"]:
    print(col)
    table(f"{D}/game_{n}cores.csv", lambda r: r["engine"], col, ["base", "new"])
print("Bank, SharedStateBench (ms per run)\n")
table(f"{D}/bank_{n}cores.csv", lambda r: r["variant"], "ms_per_run", ["base", "new"])
