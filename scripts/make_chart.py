"""Speedup over sequential at 4 cores (median of 3), from results/fine/headline_4cores.csv."""
import csv, statistics, collections
import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib.patches import FancyBboxPatch

d = collections.defaultdict(list)
for r in csv.DictReader(open("results/fine/headline_4cores.csv")):
    d[(r["problem"], r["style"])].append(float(r["median_ms"]))
med = {k: statistics.median(v) for k, v in d.items()}
problems = [("fib", "fib(38)", "ASYNCPLUS_COMPILED"), ("queens", "N-Queens 14", "ASYNCPLUS_COMPILED_BITS"),
            ("interpreter", "Interpreter", "ASYNCPLUS_COMPILED"), ("strassen", "Strassen 1024", "ASYNCPLUS_COMPILED"),
            ("mergesort", "Mergesort 8M", "ASYNCPLUS_COMPILED")]
series = [("Typical Java (16 threads)", "TYPICAL_16_THREADS", "#257de0"),
          ("Expert fork/join, tuned cutoff", "EXPERT_FJ_CUTOFF", "#f47230"),
          ("AsyncPlus, plain code + @Parallel", None, "#00b894")]
fig, ax = plt.subplots(figsize=(9, 4.6), dpi=200)
w, gap = 0.26, 0.02
for si, (name, style, color) in enumerate(series):
    for pi, (p, label, comp) in enumerate(problems):
        st = style or comp
        if (p, st) not in med:
            continue
        sp = med[(p, "SEQUENTIAL")] / med[(p, st)]
        x = pi + (si - 1) * (w + gap)
        ax.bar(x, sp, w, color=color, label=name if pi == 0 else None, zorder=2)
        if style is None:
            ax.text(x, sp + 0.06, f"{sp:.1f}×", ha="center", va="bottom", fontsize=8, color="#191919")
ax.set_xticks(range(len(problems)), [p[1] for p in problems], fontsize=9, color="#191919")
ax.set_ylabel("Speedup over sequential (×)", fontsize=9, color="#666666")
ax.axhline(1, color="#666666", lw=0.8, zorder=1)
ax.yaxis.grid(True, color="#e6e6e6", lw=0.8, zorder=0)
for s in ("top", "right", "left"):
    ax.spines[s].set_visible(False)
ax.spines["bottom"].set_color("#cccccc")
ax.tick_params(axis="y", labelsize=8, colors="#666666", length=0)
ax.tick_params(axis="x", length=0)
ax.legend(frameon=False, fontsize=8, loc="upper center", ncol=3, bbox_to_anchor=(0.5, 1.12))
ax.set_title("4 cores, median of 3 interleaved runs. Typical has no Strassen version (a top-level parallel stream gave 2.1×).",
             fontsize=7.5, color="#666666", y=-0.16)
fig.tight_layout()
fig.savefig("results/charts/speedup_4cores.png")
