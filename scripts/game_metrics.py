#!/usr/bin/env python3
"""Lines of scheduling code per engine in gamebench (comments and blank lines removed).

The game logic (Systems.java, World.java, AStar.java) is shared by every engine and not counted.
For AsyncPlus the plain loops in Systems are the same ones the sequential engine runs; what
AsyncPlus adds is four @Parallel annotations and the engine class.
"""
import re
import sys
from pathlib import Path

SRC = Path(__file__).resolve().parent.parent / "gamebench/src/main/java/io/asyncplus/game"
PRIMS = ["ExecutorService", "Future", "ForkJoinPool", "RecursiveAction", "CompletableFuture", "invokeAll",
         "BATCH", "Par.run", "Par.sumLong", "@Parallel", "synchronized", "Atomic", "ThreadLocal"]


def code_lines(text):
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return [l for l in (re.sub(r"//.*", "", l).strip() for l in text.splitlines())
            if l and not l.startswith(("import ", "package "))]


def block(text, start):
    """The lines of the class/method starting at the first line containing `start`."""
    i = text.index(start)
    depth, j = 0, text.index("{", i)
    for k in range(j, len(text)):
        depth += {"{": 1, "}": -1}.get(text[k], 0)
        if depth == 0:
            return text[i:k + 1]
    raise ValueError(start)


def prims(lines):
    joined = "\n".join(lines)
    counts = {p: len(re.findall(r"(?<![\w.])" + re.escape(p) + r"(?!\w)", joined)) for p in PRIMS}
    return " ".join(f"{p}x{c}" for p, c in counts.items() if c)


def main():
    rows = []
    seq = code_lines((SRC / "SequentialEngine.java").read_text())
    rows.append(("sequential", len(seq), prims(seq)))
    for name, f in [("typical-fixed-regions", "TypicalEngine.java"), ("expert-jobsystem", "ExpertEngine.java")]:
        lines = code_lines((SRC / f).read_text())
        rows.append((name, len(lines), prims(lines)))
    art = (SRC / "ArtemisEngine.java").read_text()
    swap = code_lines(block(art, "abstract static class ParAgentSystem"))
    rows.append(("artemis (systems + world setup)", len(code_lines(art)) - len(swap), "Artemis-odb ECS"))
    rows.append(("artemis-asyncplus (scheduler swap only)", len(swap), prims(swap)))
    ap = code_lines((SRC / "AsyncPlusEngine.java").read_text())
    ann = len(re.findall(r"^\s*@Parallel\s*$", (SRC / "Systems.java").read_text(), flags=re.M))
    rows.append(("asyncplus (engine + @Parallel annotations)", len(ap) + ann, prims(ap) + f" @Parallelx{ann} (4 loops + the 4 per-agent functions they call)"))
    w = sys.stdout
    w.write("implementation,scheduling_loc,concurrency_constructs\n")
    for r in rows:
        w.write(f"{r[0]},{r[1]},{r[2]}\n")


if __name__ == "__main__":
    main()
