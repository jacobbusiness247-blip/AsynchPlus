# AsyncPlus overnight report: automatic, fine-grained concurrency

Branch `feature/fine-grained`. Machine: 4-core cloud VM, OpenJDK 21. Every number below is a
median of 5 timed runs after 2 warm-up runs, with each (problem, style) in its own JVM.
The VM is noisy: repeat runs differ by up to about 15%.

## What was built

1. **`Par`, a runtime where every independent call is a parallel opportunity.** Code is
   written like sequential code, with no thresholds and no thread pools:

   ```java
   static long fib(int n) {
       return n < 2 ? n : Par.bothLong(Main::fib, n - 1, n - 2, Long::sum);
   }
   ```

   An opportunity costs a few nanoseconds when it is not used. It is recorded on the worker's
   own "latent" stack and runs inline like a plain call. Only when another core is hungry
   (lazy task creation) or once per 30 µs of work (heartbeat scheduling) does the runtime
   turn the *oldest* recorded opportunity, the biggest remaining piece of work, into a real
   task. Thousands of potential tasks cost almost nothing, and only a few dozen real tasks
   are created.

2. **A new work-stealing scheduler for many-socket machines.** Workers are grouped by NUMA
   node, read from `/sys/devices/system/node`. A worker steals from its own socket first and
   from other sockets only after that fails. The deques use the Cilk-5 protocol (no lock unless
   a thief races for the last task). Hot fields sit on their own cache lines, and
   `-Dasyncplus.pin=true` pins each worker to its node's CPUs, staying within the CPUs the
   process may use. `-Dasyncplus.groups=N` simulates N sockets for testing.

3. **A faster expression engine (`Expr`) for the existing AsyncPlus operators.**
   - CPU leaves now run on a pool with one worker per core. The JDK common pool used before
     held one core back, so AsyncPlus used only 3 of 4 cores. This was found with the new
     thread-usage measurement.
   - A cancellation context registers with its parent only when something in it can be
     cancelled. Before, thousands of evaluations all contended on the root context.
   - A CPU continuation runs on the thread that finished its input, instead of going back
     through the pool.
   - `shared()` values take one map operation instead of three.

4. **Allocation-free forms** `Par.bothLong(g, x, y, f)`, for the most common divide-and-conquer
   shape. fib(38) at 4 cores went from 234 ms to 78 ms.

5. **A peak-thread measurement for any code** (`ThreadUsage`). It samples every Java thread's
   CPU time each millisecond and reports the peak and mean number of threads running at the
   same time.

6. **A real-library showcase:** gzip (JDK zlib), Jackson, a spreadsheet engine and Lucene.

7. **`scripts/cloud_run.sh`:** one command that runs everything at 1, 2, 4 … up to all cores
   on a large cloud machine.

8. **The compiler step (`asyncplus-processor`).** The developer writes plain sequential Java
   and adds `@Parallel`; at compile time AsyncPlus generates a parallel twin of the method.
   See "The compiler step" below.

All 133 tests pass (core 53, projects 36, fair benchmarks 44), including new tests for `Par`
under every policy, with exceptions, concurrent callers and a simulated 2-socket layout. The
core 6 fair benchmarks show no slowdown (`results/fair/regression_*`).

## Real libraries at 4 cores (ms, lower is better)

| Task | Typical Java | Expert Java | AsyncPlus | AsyncPlus vs typical |
|---|---|---|---|---|
| gzip 128 MB of logs (JDK zlib) | 3,291 (GZIPOutputStream) | 933 (thread pool, pigz-style blocks) | **850** | **3.9× faster** |
| Jackson write 400k orders (123 MB) | 705 (ObjectMapper) | 151 (thread pool, chunks) | **141** | **5.0× faster** |
| Jackson read 400k orders (123 MB) | 534 | **298** (speculative split) | 329 | 1.6× faster |
| Spreadsheet recalc, 3M cells | 164 (sequential, POI-style) | 71 (level-parallel engine) | **68** (dataflow) | **2.4× faster** |
| Lucene: index 200k documents | 6,650 (one thread) | **3,064** (thread pool) | 3,115 | 2.1× faster |
| Lucene: 2,000 queries | 10,069 (one thread) | 2,707 (thread pool) | 2,754 | 3.7× faster |

Typical Java uses one core: peak 1 busy thread in every typical row. Expert Java and AsyncPlus
both keep all 4 cores busy (peak 4; mean 2.3–4.0, lowest for Lucene indexing, where
Lucene's own flushing limits it). AsyncPlus ties or beats the expert version
in every row but one (Jackson read, 10% slower, within this VM's noise), with much less code.
These are lines in the method that does the work:

| Task | Expert Java | AsyncPlus |
|---|---|---|
| gzip | 17 | 6 |
| Jackson write / read | 17 / 20 | 6 / 9 |
| Spreadsheet engine | 28 (level scheduler) | 21 (the graph is the program) |
| Lucene indexing | 19 | 13 |

The gzip output is a single standard gzip member that any `gunzip` reads, with the same
compression ratio as GZIPOutputStream (0.275). The Jackson output is byte-for-byte identical to
ObjectMapper's.

## Fine-grained parallelism (ms; 4 cores unless noted)

The problems are written with **no cutoffs**: every recursive call is a parallel opportunity.
"Typical" is a fixed pool of 16 threads with a coarse split, the way most Java code is written.
"Expert" is fork/join with a hand-tuned sequential cutoff.

| Problem | Sequential | Typical (16 threads) | Expert fork/join | Fork/join, no cutoff | AsyncPlus Par | AsyncPlus before (Expr) |
|---|---|---|---|---|---|---|
| Interpreter, 8M-node syntax tree | 133 | 50 | 50 | 150 | **47** | 1,200 |
| Mergesort 8M ints | 1,147 | 383 | 382 | 487 | **385** | |
| N-Queens 14 | 211 | 63 | **58** | 202 | 120 | |
| fib(38), zero work per call | 133 | 51 | **37** | 672 | 78 | 27,050 |

What the thread measurement shows (mean busy threads of 4 at 4 cores):

| Problem | Typical (16 threads) | AsyncPlus |
|---|---|---|
| Interpreter (uneven tree) | 2.09 | 3.77 |
| Mergesort | 2.80 | 3.20 |
| fib | 3.28 | 3.97 |

With a fixed coarse split, uneven work leaves cores idle (2.1 of 4 on the interpreter).
AsyncPlus keeps them busy because work is split wherever and whenever a core is hungry. A
16-thread program can never use more than 16 cores; AsyncPlus has no such ceiling.

Scaling of AsyncPlus Par (best policy) against its own 1-core time: interpreter 2.8× at
4 cores, mergesort 3.4×, fib 3.9×, N-Queens 3.0×.

**Cost of the safety net.** With one core, an unused opportunity still costs something.
Single-core time relative to plain sequential code: mergesort 1.2×, interpreter 1.4–1.5×,
N-Queens 1.9×, fib 2.0×. fib does no work per call, so it is the worst case; with the
allocation-free form it measured 2.0×. For comparison, Cilk-5's published overhead on fib is
3.6× (Frigo, Leiserson and Randall, PLDI 1998), on different hardware, so this is an
indication, not a head-to-head result. Real functions that do some work per call pay
proportionally less. Fork/join without a cutoff pays 1.1–16× (fib: 16×).

**From the old AsyncPlus expressions to `Par`:** fib(38) went from about 27 s in the final run
(10–35 s across runs; one expression per call, scaled from fib(22)) to 78 ms, roughly 350×
faster. The interpreter went from 1,200 ms to
47 ms.

## The compiler step: plain Java in, parallel Java out

The developer writes ordinary sequential code, with no AsyncPlus calls, no cutoffs and no
threads:

```java
@Parallel
public static long eval(Node n) {
    return n.op == 0 ? leaf(n.value) : apply(n.op, eval(n.left), eval(n.right));
}

@Parallel
public static void sort(int[] a, int[] tmp, int lo, int hi) {
    if (hi - lo < 2) return;
    int mid = (lo + hi) >>> 1;
    sort(a, tmp, lo, mid);
    sort(a, tmp, mid, hi);
    merge(a, tmp, lo, mid, hi);
}
```

A standard Java annotation processor, which runs inside `javac` with no build-tool plugin,
generates `PlainPar` with the same methods. Independent calls in it become `Par`
opportunities, using the allocation-free form where the shape allows:

```java
public static long eval(Node n) {
    return n.op == 0 ? leaf(n.value)
        : Par.bothLong(PlainPar::eval, n.left, n.right, (a, b) -> apply(n.op, a, b));
}
```

It recognises three patterns: `f(x) OP g(y)`; a call whose arguments include two calls; and
two consecutive call statements. The contract is the dissertation's: annotated code must not
write shared state.

Results at 4 cores (ms). The generated code runs plain sequential source with no changes:

| Problem | Sequential | Typical (16 threads) | Expert fork/join (tuned cutoff) | **Compiled AsyncPlus** |
|---|---|---|---|---|
| Interpreter, 8M nodes | 133 | 50 | 50 | **37** |
| Mergesort 8M | 1,147 | 383 | 382 | **372** |
| fib(38) | 133 | 51 | **37** | 96 (best run 79) |

On the interpreter, compiled AsyncPlus is 3.6× faster than sequential and 25% faster than
both the typical and the expert hand-parallelized versions. Its uneven tree is split wherever
a core is hungry, not at fixed depths or sizes. On mergesort it matches them. fib, which does
no work per call, is the one case where a hand-tuned cutoff still wins. At 1 core the compiled
code costs 1.3× (interpreter), 1.1× (mergesort) and 2.2× (fib) the sequential time.

## What changed on the way (all measured)

| Change | Before | After |
|---|---|---|
| Allocation-free `bothLong(g, x, y, f)` | fib 234 ms | 78 ms |
| Skip storing the same function in the same latent slot | fib 1-core 572 ms | 293 ms |
| CPU pool sized to all cores, not the JDK common pool | gzip 1,291 ms (3 cores busy) | 850 ms (4) |
| Lazy cancellation registration, inline continuations, one-step `shared()` | spreadsheet 86 ms | 64–68 ms |
| A worker waiting on a thief counts as hungry | fib at 2 cores 812 ms | 549 ms |
| One JVM per style (methodology) | later styles up to 2× slower from JIT profile pollution | fair timings |

Tried and dropped: "split the current call when the deque is empty" (lazy binary splitting
without a latent stack) was 10–80× slower than promoting the oldest opportunity, because it
forks tiny tasks deep in the recursion. That result supports the oldest-first design.

## Where AsyncPlus wins, and where it can't

- **Wins:** a single large operation on a machine with spare cores, in code a developer would
  otherwise leave sequential or split coarsely. Examples are compressing, serializing,
  recalculating, indexing and searching. Here it was 1.6–5× faster than typical Java at 4 cores,
  and the gap should grow with the core count: typical code stays at 1 core or at its 16
  threads.
- **Ties:** with expert Java that already uses a thread pool well. AsyncPlus matches it with
  about half the code.
- **Can't win:** against an expert's hand-tuned cutoff on zero-work recursion (fib: 78 vs
  37 ms), on a server already saturated with requests (no idle cores), or past the sequential
  part of a program (Amdahl's law; Jackson read is limited by its sequential split).

## Not done yet, and what it needs

- **Many-core and many-socket runs.** This VM has 4 cores and 1 socket, so the NUMA features
  are tested for correctness with a simulated 2-socket layout, but not measured. Running
  `scripts/cloud_run.sh` on, for example, an AWS c7a.48xlarge (192 cores) or a u7inh
  (16 sockets, 1,920 vCPUs) answers the many-core question. It needs a cloud account.
- **More compiler-step patterns**: loops over independent iterations, and independent local
  declarations (`long a = f(x); long b = g(y);`). It also needs a check of the "no shared
  writes" contract at compile time, which needs type attribution (a javac plugin rather than
  an annotation processor).
- **Jackson parsing** is limited by finding split points sequentially; a parallel structural
  scan (as in simdjson) would lift it.

## Files

- Runtime: `asyncplus-core/src/main/java/io/asyncplus/{Par,Scheduler,Topology}.java`, and
  engine changes in `{Ctx,Eval,Expr,AsyncRuntime}.java`.
- Fine-grained benchmark: `fairbench/.../fine/`, results in `results/fine/fine_{1,2,4}cores.csv`.
- Showcase: `showcase/`, results in `results/showcase/showcase_4cores.csv`.
- Scripts: `scripts/run_fine.sh`, `scripts/run_showcase.sh`, `scripts/cloud_run.sh`.
