"""Median over repeats of results/fine/headline_<n>cores.csv, as a markdown table."""
import csv, statistics, sys, collections
cores = sys.argv[1:] or ["1", "4"]
data = collections.defaultdict(list)
styles, problems = [], []
for c in cores:
    for r in csv.DictReader(open(f"results/fine/headline_{c}cores.csv")):
        data[(c, r["problem"], r["style"])].append(float(r["median_ms"]))
        if r["style"] not in styles: styles.append(r["style"])
        if r["problem"] not in problems: problems.append(r["problem"])
for c in cores:
    print(f"\n{c} cores (median of repeats, ms; n = repeats)\n")
    print("| style | " + " | ".join(problems) + " |")
    print("|---|" + "---|" * len(problems))
    for s in styles:
        cells = []
        for p in problems:
            v = data.get((c, p, s))
            cells.append(f"{statistics.median(v):.0f} (n={len(v)})" if v else "")
        print(f"| {s} | " + " | ".join(cells) + " |")
