#!/usr/bin/env python3
"""Counts lines of code and concurrency primitives in each implementation of each project.

Usage: python3 scripts/code_metrics.py > results/code_metrics.csv
"""
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent / "projects/src/main/java/io/asyncplus/projects"

PROJECTS = {
    "p1foo": {
        "SequentialFoo": "sequential",
        "ThreadsAndLocksFoo": "threadsAndLocks",
        "PlainJavaFoo": "plainJava",
        "PlainJavaFooParallel": "plainJava (parallel A,B)",
        "AsyncPlusFoo": "asyncPlus",
        "AsyncPlusFooParallel": "asyncPlus (parallel A,B)",
    },
    "p2aggregator": {
        "SequentialPageBuilder": "sequential",
        "PlainJavaPageBuilder": "plainJava",
        "AsyncPlusPageBuilder": "asyncPlus",
    },
    "p3hedge": {
        "SequentialClient": "sequential",
        "PlainJavaClient": "plainJava",
        "AsyncPlusClient": "asyncPlus",
    },
    "p4divide": {
        "SequentialSorter+SequentialTreeEvaluator": "sequential",
        "PlainJavaSorter+PlainJavaTreeEvaluator": "plainJava",
        "AsyncPlusSorter+AsyncPlusTreeEvaluator": "asyncPlus",
    },
    "p5crawler": {
        "SequentialCrawler": "sequential",
        "PlainJavaCrawler": "plainJava",
        "AsyncPlusCrawler": "asyncPlus",
    },
}

# Low-level concurrency constructs a developer has to reason about directly.
PRIMITIVES = [
    r"\bsynchronized\b", r"\bvolatile\b", r"\bnew Thread\b", r"\.wait\(", r"\.notify(All)?\(",
    r"\.interrupt\(", r"\bExecutorService\b", r"\bFuture<", r"\bCompletionService\b",
    r"\bCountDownLatch\b", r"\bSemaphore\b", r"\bPhaser\b", r"\bReentrantLock\b",
    r"\bAtomic\w+\b", r"\bForkJoinPool\b", r"\bRecursive(Task|Action)\b", r"\.cancel\(",
    r"\bTimeoutException\b", r"\bExecutionException\b", r"\bInterruptedException\b",
    r"\.(fork|join)\(", r"\bConcurrent\w+\b", r"\.(poll|take|acquire|release|arrive\w*|register)\(",
]


def code_lines(text):
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    lines = []
    for line in text.splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("//") or stripped.startswith("import ") \
                or stripped.startswith("package "):
            continue
        lines.append(re.sub(r"//.*", "", line))
    return lines


def main():
    print("project,impl,loc,concurrency_primitives")
    for project, impls in PROJECTS.items():
        for classes, label in impls.items():
            loc = 0
            prims = 0
            for cls in classes.split("+"):
                lines = code_lines((ROOT / project / f"{cls}.java").read_text())
                loc += len(lines)
                body = "\n".join(lines)
                prims += sum(len(re.findall(p, body)) for p in PRIMITIVES)
            print(f"{project},{label},{loc},{prims}")


if __name__ == "__main__":
    sys.exit(main())
