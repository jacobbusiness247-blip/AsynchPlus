# AsyncPlus fair benchmarks: core 6 results

Six problems, each written in up to five styles (sequential Java, classic Java with executors
and locks, modern Java with fork/join, parallel streams and CompletableFuture, structured
concurrency on JDK 21 preview, the approach of a published reference suite, and AsyncPlus).
All parallel styles of a problem share the same algorithm and work-splitting so that only
the concurrency style differs. Machine: 4-core cloud VM, OpenJDK 21 with `--enable-preview`.

**Short answer to the hypothesis.** On this machine AsyncPlus is never faster than the best
plain-Java version. It ties on tree-shaped CPU work and on I/O-bound services, and as first
written it loses badly on fine-grained shared state (4.5× slower than modern Java at 4 cores).
A new `parFor` operator plus synchronous guarded updates closes that gap completely (196 ms vs
207 ms). AsyncPlus code is the shortest in all six problems and uses no raw Java concurrency
primitives.

## 1. CPU problems: time per run (ms, lower is better)

JMH, 3×2 s warm-up, 5×3 s measurement. Cores limited with `taskset` plus
`-XX:ActiveProcessorCount`, and the common fork/join pool set to the same size. 4 cores: 2
forks (10 samples). 1 and 2 cores: 1 fork (5 samples). Sequential was run at 4 cores only.

### Binary trees (Benchmarks Game, depth 21)

| Style | 1 core | 2 cores | 4 cores | Speed-up over sequential at 4 cores |
|---|---|---|---|---|
| Sequential | | | 4,236 | 1.0× |
| Classic (fixed pool, 16 chunks) | 6,728 ± 3,498 | 2,611 ± 225 | 1,379 | 3.07× |
| Modern (parallel stream, 16 chunks) | 7,766 ± 2,210 | 2,480 ± 776 | 1,365 | 3.10× |
| Reference (per-depth pool) | 6,106 ± 912 | 2,777 ± 543 | 1,585 | 2.67× |
| AsyncPlus (64 chunks) | 6,293 ± 907 | 2,806 ± 1,338 | 1,431 | 2.96× |

Binary trees is dominated by allocation and GC, so the error bars are wide, most of all at
1 core. Within that noise, Classic, Modern and AsyncPlus tie, and Reference is a bit slower.

### Unbalanced tree search (UTS, ~2.87 M nodes)

| Style | 1 core | 2 cores | 4 cores | Speed-up at 4 cores |
|---|---|---|---|---|
| Sequential | | | 1,782 | 1.0× |
| Classic | 1,796 | 888 | 452 | 3.94× |
| Modern (fork/join) | 1,820 | 892 | 463 | 3.85× |
| Reference (on-demand splitting) | 1,846 | 883 | 459 | 3.88× |
| AsyncPlus | 1,779 | 895 | 459 | 3.88× |

All styles scale almost linearly, and the differences are within the error bars (about 1–2%).

### Bank transfers (shared state: 10 k accounts, 1 M transfers)

| Style | 1 core | 2 cores | 4 cores | Speed-up at 4 cores |
|---|---|---|---|---|
| Sequential | | | 515 | 1.0× |
| Classic (64 tellers, synchronized) | 543 | 358 | 232 | 2.22× |
| Modern (parallel stream + ReentrantLock) | 520 | 342 | 201 | 2.56× |
| Reference (64 actor shards) | 926 | 509 | 335 | 1.54× |
| AsyncPlus (async one-permit Limiter per account) | 1,362 | 1,232 | 900 | **0.57×** |

As first written, AsyncPlus at 4 cores is slower than plain sequential Java. Section 4 explains
why and shows the fix.

## 2. I/O problems: latency under open-loop load (ms)

Real HTTP mock services on localhost, with an open-loop load generator so slow responses do
not lower the offered load. Styles run in shuffled order.

| Problem (load) | Style | p50 | p90 | p99 | max | Notes |
|---|---|---|---|---|---|---|
| API gateway fan-out (300 req/s × 3,000) | Classic | 105.7 | 134.3 | 158.2 | 185.6 | |
| | Modern | 106.0 | 133.1 | 152.2 | 189.1 | |
| | Structured | 105.8 | 135.4 | 154.6 | 188.0 | |
| | AsyncPlus | 105.8 | 134.5 | 154.5 | 187.3 | |
| | Sequential | 367.4 | 409.6 | 454.7 | 517.4 | 447 of 3,000 failed |
| AI agent (25 tasks/s × 400) | Classic | 638.3 | 982.6 | 1,290.6 | 1,370.4 | |
| | Modern | 644.8 | 1,048.9 | 1,324.8 | 1,609.0 | |
| | Structured | 650.4 | 1,038.3 | 1,350.8 | 1,690.7 | |
| | AsyncPlus | 653.9 | 1,020.6 | 1,326.5 | 1,414.0 | |
| | Sequential | 955.9 | 1,415.6 | 1,819.3 | 2,211.5 | |
| RAG search (40 queries/s × 600) | Classic | 447.9 | 618.8 | 659.1 | 784.0 | |
| | Modern | 441.2 | 558.6 | 658.6 | 720.4 | |
| | AsyncPlus | 443.6 | 640.8 | 700.8 | 795.2 | |
| | Sequential | 356.9 | 901.6 | 1,251.9 | 1,355.1 | |

All concurrent styles are within a few percent of each other on every problem. Modern has the
best RAG tail (p99 659 vs 701 ms for AsyncPlus). AsyncPlus's agent max (1,414 ms) is lower than
Modern's and Structured's, but a single maximum is weak evidence.

### Deadline clean-up (100 agents, 3 s deadline, slow world)

| Style | Timeouts | Calls made | Calls still running 50 ms after return | ms until idle |
|---|---|---|---|---|
| Classic | 100 | 659 | 167 | 4,276 |
| Modern | 78 | 725 | 172 | 3,969 |
| Structured | 100 | 657 | 151 | 4,186 |
| AsyncPlus | 100 | 645 | 145 | 4,366 |

Once the review fixes made every style cancel its work, the clean-up advantage AsyncPlus had
in the first project (0 vs 4,700 ms drain) is gone: all styles leave a similar number of
in-flight calls that finish on their own. Modern timed out on 78 of 100 because its hedge path
can return a backup answer just under the deadline.

## 3. Code size

Code lines (no blanks, comments or imports) and raw Java concurrency primitives (locks,
executors, futures, atomics, fork/join, scopes, interrupts, timeouts). AsyncPlus has none by
construction; its operators (`par`, `race`, `limit`, `timeout` and so on) are not counted, so
the primitive column shows how much hand-written concurrency each style needs, not overall
complexity.

| Problem | Sequential | Classic | Modern | Structured | Reference | AsyncPlus |
|---|---|---|---|---|---|---|
| Binary trees | 13 / 0 | 39 / 7 | 28 / 1 | | 22 / 4 | **21 / 0** |
| UTS | 10 / 0 | 45 / 15 | 33 / 2 | | 51 / 3 | **22 / 0** |
| Bank | 24 / 0 | 53 / 12 | 41 / 9 | | 68 / 8 | **35 / 0** |
| Gateway fan-out | 25 / 0 | 42 / 21 | 32 / 25 | 48 / 7 | | **16 / 0** |
| AI agent | 48 / 2 | 117 / 32 | 89 / 32 | 73 / 10 | | **25 / 0** |
| RAG search | 14 / 0 | 34 / 10 | 14 / 7 | | | **12 / 0** |

The gap is largest where the concurrency logic is richest: the agent (retry on 429, concurrency
cap, hedging, per-tool timeouts, overall deadline) is 25 lines in AsyncPlus vs 73–117 in Java.
On plain data-parallel loops the gap is small.

## 4. Shared state: why AsyncPlus lost on the bank problem, and a fix

**Cause.** Contention is low (10 k accounts, 16 transfers in flight), so the time is not lost
waiting for locks. Each transfer is its own expression tree: a CPU leaf for the fraud check
(about 0.5 µs of work), submitted to the pool as a separate task with its own
CompletableFuture and cancel hook, then two asynchronous one-permit Limiters. That adds roughly
0.8 µs of overhead per transfer. It also scales badly: every leaf registers and removes a
cancel hook in one context shared by all transfers, so cores contend on it (1,362 → 900 ms from
1 to 4 cores, where Modern goes 520 → 201).

**Two new operators** (in `asyncplus-core`, tests pass):

- `Async.atomic(guards, keyA, keyB, body)`: runs a short body inline, on the current thread,
  holding lock stripes for both keys taken in a global order (no deadlock). The body is a plain
  function, not an `Expr`, so the type system keeps asynchronous work out of the critical
  section. Backed by the new `Guards` class.
- `Async.parFor(n, grain, body)`: a data-parallel loop that runs indices in chunks, one CPU
  leaf per chunk, so the per-expression cost is paid once per chunk.

**Results** (`SharedStateBench`, ms per 1 M transfers, 1 fork, 4 samples):

| Variant | 1 core | 4 cores |
|---|---|---|
| Modern Java (parallel stream + ReentrantLock) | 532 | 207 |
| AsyncPlus, async Limiter per account (original) | 1,419 | 927 |
| AsyncPlus, `atomic` per transfer | 893 | 609 |
| AsyncPlus, `parFor` + guarded update | **530** | **196** |

Replacing the async lock with `atomic` removes about a third of the cost. The rest is the
per-transfer expression, which `parFor` removes. With both, AsyncPlus matches modern Java.

**Guidance this suggests for AsyncPlus users**, from cheapest to most general:

1. Do not share: partition the data and give each partition one owner, or keep per-worker
   results and merge them at the end with `reduce`.
2. Commutative updates (counters, sums, sets): use adders or other mergeable accumulators;
   no lock needed.
3. Short updates of a few keys: `atomic` with `Guards` (synchronous, ordered, never yields).
4. Critical sections that must wait for I/O: the async `Limiter`; it holds no thread while
   waiting, but costs a queue hop per acquire.
5. Fine-grained work (under about 10 µs per item): use `parFor` with a grain, not one
   expression per item.

A further step worth studying is letting expressions declare which keys they touch, so the
scheduler can order conflicting expressions itself (as OpenMP task dependencies do) and debug
builds can flag undeclared sharing. That would keep the dissertation's model free of
hand-written locks.

## 5. Limitations

- One 4-core cloud VM. No scaling past 4 cores, and the plan's 16–192-core runs are still to
  do. The VM restarted twice; the 4-core run was completed in parts (bank and binary trees from
  `cpu_4cores_part1.log`, UTS from `cpu_4cores_uts.json`).
- 1- and 2-core CPU runs used one JMH fork, so their error bars are wider.
- JDK 21 with preview features (structured concurrency). JDK 25 could not be downloaded here.
- Binary-trees chunk counts were tuned at depth 19 without core pinning.
- The `Limiter` releases its permit when an interrupted leaf's future completes, before the
  leaf's thread has unwound.
- The shared-state operators were added after the main runs, and measured on the bank problem
  only.
- The AI-assisted coding study from the plan is not done yet.

## Files

- `cpu_{1,2}cores.json`, `cpu_4cores_part1.log`, `cpu_4cores_uts.json`: CPU runs.
- `io.csv`: I/O latency and deadline tables. `code_metrics.csv`: code size.
- `shared_{1,4}cores.json`: shared-state follow-up. `tuning.csv`: tuning sweeps.
- Reproduce with `scripts/run_fair.sh 1 2 4` and
  `java -jar fairbench/target/fairbench.jar SharedStateBench`.
