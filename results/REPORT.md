# AsyncPlus benchmark report

Run on 2026-12-04 on a 4-vCPU Linux container, OpenJDK 21.0.13, JMH 1.37 (1 fork;
SampleTime projects: 3 × 1 s warm-up, 5 × 2 s measurement). Raw data:
[`jmh.json`](jmh.json), [`jmh.log`](jmh.log), [`extra_metrics.csv`](extra_metrics.csv),
[`code_metrics.csv`](code_metrics.csv). Remote services are simulated with sleeps
(see `projects/.../common/Sim.java`), so absolute times reflect the simulated latencies.

## Verdict on the hypothesis

The hypothesis was that AsyncPlus lets you write much more concurrent and efficient code
than standard Java.

- **Against sequential Java:** confirmed. AsyncPlus is 1.5× to 43× faster (mean latency or run time) across the
  projects where the requirement allows concurrency, and cuts p99 latency by 2.1× to 2.8× where tails matter.
- **Against hand-written concurrent Java:** same speed, within 0% to 5% (inside the
  measurement error in most cases), because both run on the same JVM threads. AsyncPlus
  did not make correct concurrent code faster; it made it shorter and simpler.
- **Code:** the AsyncPlus versions are 42% to 80% shorter than the concurrent Java
  versions and use no locks, latches, futures or semaphores (0 to 2 primitives against
  4 to 25).
- **Requirement change** (dissertation Section 5.4.1, run A and B in parallel): 1 changed
  line in AsyncPlus, 15 changed lines in concurrent Java.
- **Where the model itself wins:** in the crawler, waiting work holds no thread, so after
  the deadline every call stopped at once; the concurrent Java version needed up to
  4.7 s to wind down the ~40,000 threads it had parked, and crawled 9% fewer pages per
  second.

## Results by project

### 1. Dissertation example: Foo with timeout

A and B take about 10 ms each; the timeout is 100 ms.

| Version | Mean (ms) | p99 (ms) | Lines | Primitives |
| --- | --- | --- | --- | --- |
| Sequential Java (A then B) | 20.26 | 21.08 | 10 | 0 |
| Threads and locks, as in Chapter 3 | 20.57 | 22.03 | 46 | 9 |
| Concurrent Java, A then B | 20.62 | 22.14 | 17 | 4 |
| AsyncPlus, A then B | 20.78 | 21.68 | 7 | 0 |
| Concurrent Java, A and B in parallel | 10.34 | 10.76 | 18 | 6 |
| AsyncPlus, A \|+\| B | 10.37 | 10.62 | 7 | 0 |

The sequential version cannot return at the timeout; it only notices afterwards. Changing
to parallel A and B changed 15 lines of the concurrent Java method and 1 line in AsyncPlus
(`seq(a, b).map(...)` to `a.plus(b)`).

### 2. Product page aggregator

Six services with a heavy tail (5% of calls 6× slower); reviews and recommendations fall
back to empty after 40 ms.

| Version | Mean (ms) | p50 (ms) | p99 (ms) | Lines | Primitives |
| --- | --- | --- | --- | --- | --- |
| Sequential Java | 84.5 | 68.8 | 182.6 | 21 | 0 |
| Concurrent Java | 34.8 | 26.9 | 103.3 | 32 | 16 |
| AsyncPlus | 33.9 | 26.9 | 85.2 | 17 | 0 |

The p99 gap between concurrent Java and AsyncPlus comes from one run and is not claimed
as significant.

### 3. Hedged requests to replicas

Three replicas, about 5 ms per read, 10% of reads 10× slower; hedge after 8 ms.

| Version | Mean (ms) | p50 (ms) | p99 (ms) | Replica calls per request | Lines | Primitives |
| --- | --- | --- | --- | --- | --- | --- |
| Sequential Java (primary only) | 9.72 | 5.19 | 58.1 | 1.000 | 6 | 0 |
| Concurrent Java | 6.26 | 5.41 | 20.9 | 1.117 | 35 | 9 |
| AsyncPlus (`hedge`) | 6.32 | 5.46 | 21.0 | 1.107 | 7 | 0 |

Hedging cuts p99 latency 2.8× for about 11% extra calls; both concurrent versions behave
the same, and the AsyncPlus one is a single expression.

### 4. CPU-bound divide and conquer

Merge sort of 4 million ints and an arithmetic tree with 20,000 expensive leaves.

| Version | Merge sort (ms) | Expression tree (ms) | Lines | Primitives |
| --- | --- | --- | --- | --- |
| Sequential Java | 341.7 ± 17.9 | 64.2 ± 3.0 | 22 | 0 |
| Concurrent Java (fork/join) | 144.0 ± 6.6 | 21.7 ± 1.3 | 64 | 6 |
| AsyncPlus | 150.3 ± 22.6 | 22.6 ± 0.8 | 37 | 0 |

This is the overhead stress test: AsyncPlus is 4% slower than hand-written fork/join, and
both are 2.3× (sort) and 2.9× (tree) faster than sequential code on 4 cores.

### 5. Deadline-bound web crawler

Simulated site, about 5 ms per fetch with a heavy tail, at most 64 fetches in flight.

| Version | Full crawl, 2,000-page site (ms) | Pages fetched in 1 s, 50,000-page site | Time until all calls stopped after the deadline (ms) | Lines | Primitives |
| --- | --- | --- | --- | --- | --- |
| Sequential Java | 6,731 | 145 | 0 | 24 | 1 |
| Concurrent Java | 160 | 9,205 | 4,700 | 58 | 25 |
| AsyncPlus | 155 | 10,075 | 0 | 22 | 2 |

The concurrent Java version follows the usual pattern of one task per page waiting on a
semaphore. At the deadline tens of thousands of parked threads must be interrupted and
unwound, which delays the stop. AsyncPlus's `limit` queues waiting work without a thread.
A plain-Java design with a bounded worker pool would avoid this, at the cost of more code.

## Threats to validity

- Simulated services and a single 4-core machine; real network I/O and more cores may
  change absolute numbers, not the relative picture.
- The concurrent Java baselines are idiomatic `ExecutorService`, `Future`, fork/join and
  `Semaphore` code on virtual threads. `CompletableFuture` chains would be shorter than
  these baselines but still need manual cancellation and timeout handling.
- One JMH fork per benchmark; differences under 5% between the two concurrent versions
  are within noise.
- Lines and primitives are counted by `scripts/code_metrics.py` over the implementation
  classes only (imports, comments and blank lines excluded).

## Correctness

`mvn install` runs 38 library tests and 36 project tests. Every implementation of every
project is checked for the specified result (Foo 200 times, the product page 300 times,
replica reads 300 times, 6 sort sizes, 5 random trees, 20 full crawls compared with a
reference breadth-first search) and, for the concurrent versions, that timeouts and
deadlines are met and no simulated call is left running.
