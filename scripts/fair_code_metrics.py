#!/usr/bin/env python3
"""Counts code lines and concurrency primitives in each style of each fair benchmark problem.

Usage: python3 scripts/fair_code_metrics.py > results/fair/code_metrics.csv
"""
import pathlib
import re

ROOT = pathlib.Path(__file__).resolve().parent.parent / "fairbench/src/main/java/io/asyncplus/fair"
STYLES = ["Sequential", "Classic", "Modern", "Structured", "Reference", "AsyncPlus"]
PRIMS = re.compile(r"\b(synchronized|ReentrantLock|lock\(\)|unlock\(\)|ExecutorService|Executors\.|submit\(|Future|"
                   r"CompletableFuture|RecursiveTask|RecursiveAction|fork\(\)|join\(\)|StructuredTaskScope|"
                   r"Semaphore|CountDownLatch|AtomicInteger|AtomicLong|AtomicBoolean|volatile|interrupt|"
                   r"cancel\(|shutdown|await|parallelStream|orTimeout|completeOnTimeout)")


def code_lines(text):
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    out = []
    for line in text.splitlines():
        s = line.strip()
        if not s or s.startswith("//") or s.startswith("import ") or s.startswith("package "):
            continue
        out.append(s)
    return out


print("problem,style,code_lines,concurrency_primitives")
for d in sorted(p for p in ROOT.iterdir() if p.is_dir() and p.name not in ("common", "harness")):
    for style in STYLES:
        for f in d.glob(style + "*.java"):
            lines = code_lines(f.read_text())
            prims = sum(len(PRIMS.findall(l)) for l in lines)
            print(f"{d.name},{style.upper()},{len(lines)},{prims}")
