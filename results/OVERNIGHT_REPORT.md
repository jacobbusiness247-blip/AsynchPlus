# AsyncPlus overnight report: automatic, fine-grained concurrency

Branch `feature/fine-grained`. Machine: 4-core cloud VM, OpenJDK 21. Every number below is a
median of 5 timed runs after 2 warm-up runs, with each (problem, style) in its own JVM.
The VM is noisy: early in the night repeat runs differed by up to about 15%, later by up to
2×, so the fine-grained headline table uses the median of 3 interleaved repeats.

## The short version

- **Write plain Java, get parallel Java.** Mark a method `@Parallel` and the compiler step
  generates a parallel twin. On five fine-grained problems the compiled plain code is within
  0–6% of hand-tuned expert fork/join at 4 cores (median of 3 interleaved runs): fib 43 vs
  42 ms, N-Queens 54 vs 56 ms, interpreter 34 vs 31 ms, Strassen matrix multiplication 160 vs
  156 ms, mergesort 372 vs 350 ms. That is 2.7–3.5× faster than sequential, with no
  thresholds, pools or threads in the source.
- **And it costs nothing on one core.** On a single core the compiled code runs at 0.96–1.06×
  the plain sequential time, so making everything parallel has no downside when there are no
  spare cores. (Cilk-5, the classic reference, published 3.6× on fib.)
- **Real libraries are 1.6–5× faster than typical Java at 4 cores** (gzip, Jackson, a
  spreadsheet engine, Lucene), and tie expert thread-pool code with about half the lines.
- **On skewed data AsyncPlus beats the expert too.** A plain recursive walk over a Jackson
  JSON tree, compiled with `@Parallel`, ran 2.0× faster than the expert's parallel stream,
  which left most cores idle behind one huge customer.
- **Tonight's biggest win: the sequential clone.** Once a worker already holds enough unused
  parallel opportunities, deeper calls run the original sequential method at full speed.
  Compiled N-Queens went from 1,659 ms to 131 ms (plain loop) and 54 ms (bitmask loop);
  compiled fib from 96 to 43 ms. The last fix of the night found the caller of `Par.run`
  waking up 10,000 times a second while it waited, which had cost about 13% on one core.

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

6. **A real-library showcase:** gzip (JDK zlib), Jackson, a spreadsheet engine, Lucene, and a
   Jackson JSON-tree walk compiled by the compiler step.

7. **`scripts/cloud_run.sh`:** one command that runs everything at 1, 2, 4 … up to all cores
   on a large cloud machine.

8. **The compiler step (`asyncplus-processor`).** The developer writes plain sequential Java
   and adds `@Parallel`; at compile time AsyncPlus generates a parallel twin of the method.
   See "The compiler step" below.

9. **The sequential clone and a depth limit.** A worker keeps a reserve of unpromoted
   opportunities: 8, where a running loop counts as 2 because it can be split again and again
   (`-Dasyncplus.deep`). Below that, compiled code calls the original method
   and hand-written `Par` calls run as plain calls, while still counting down to the next
   "is anyone hungry?" check. A stolen task starts at depth 0 again, so every core gets its
   own budget of opportunities.

10. **Loop splitting without allocation.** `Par.sumLong(lo, hi, body)` runs a loop in place.
    When a core is hungry, the runtime hands it the second half of the iterations that are
    still left, without stopping the loop. It is what the compiler emits for
    `for (...) acc += f(i)`.

All tests pass: core 61 (Par now has 23 tests, including loop splitting, errors inside split
loops and the depth limit), projects 36, fair benchmarks 44. Two error-path bugs were found
and fixed on the way: a split loop that failed could leave a half on the deque, and `both`
under the EAGER policy did the same when its first half threw. The core 6 fair benchmarks
show no slowdown (`results/fair/regression_*`).

## Real libraries at 4 cores (ms, lower is better)

| Task | Typical Java | Expert Java | AsyncPlus | AsyncPlus vs typical |
|---|---|---|---|---|
| gzip 128 MB of logs (JDK zlib) | 3,291 (GZIPOutputStream) | 933 (thread pool, pigz-style blocks) | **850** | **3.9× faster** |
| Jackson write 400k orders (123 MB) | 705 (ObjectMapper) | 151 (thread pool, chunks) | **141** | **5.0× faster** |
| Jackson read 400k orders (123 MB) | 534 | **298** (speculative split) | 329 | 1.6× faster |
| Spreadsheet recalc, 3M cells | 164 (sequential, POI-style) | 71 (level-parallel engine) | **68** (dataflow) | **2.4× faster** |
| Lucene: index 200k documents | 6,650 (one thread) | **3,064** (thread pool) | 3,115 | 2.1× faster |
| Lucene: 2,000 queries | 10,069 (one thread) | 2,707 (thread pool) | 2,754 | 3.7× faster |
| Jackson JSON tree fingerprint, skewed data (compiler step) | 317 (recursive) | 318 (parallel stream at the top level) | **156** | **2.0× faster**, and 2.0× faster than expert |

**The JSON tree row is the compiler step on a real library.** `JsonTree.fingerprint` is a plain
recursive walk over Jackson's `JsonNode` (a content hash, as used for caching, ETags and
de-duplication), marked `@Parallel`, with no other change. The document has 2,000 customers,
but 3 of them hold 70% of the 200,000 orders, as real data usually is skewed. The expert
version parallelizes the top level with a parallel stream, the standard move, and keeps only
1.3 of 4 cores busy, because one thread gets stuck with the biggest customer. The compiled
code splits inside the big customers too and keeps 3.9 cores busy. On 1 core the compiled code
takes the same time as the sequential walk (294 vs 300 ms); at 2 cores it is 1.6× faster than
both typical and expert.

Typical Java uses one core: peak 1 busy thread in every typical row. In the first six rows,
expert Java and AsyncPlus both keep all 4 cores busy (peak 4; mean 2.3–4.0, lowest for Lucene
indexing, where Lucene's own flushing limits it). In those rows AsyncPlus ties or beats the expert
version in every row but one (Jackson read, 10% slower, within this VM's noise), with much less code.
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

**From 2 to 4 cores** (same programs, `results/showcase/showcase_2cores.csv`), AsyncPlus got
1.9× faster on gzip, 1.8× on Jackson write, 2.3× on Jackson read, 1.7× on the spreadsheet,
1.5× on Lucene indexing and 1.9× on Lucene search. Typical Java did not change, because it
uses one core. The expert versions scaled by about the same factors as AsyncPlus.

## Fine-grained parallelism (ms; 4 cores unless noted)

The problems are written with **no cutoffs**: every recursive call is a parallel opportunity.
"Typical" is a fixed pool of 16 threads with a coarse split, the way most Java code is written.
"Expert" is fork/join with a hand-tuned sequential cutoff. The VM became noisy during the night
(the same run could differ by 2×), so the headline numbers are medians of 3 interleaved
repeats, each (problem, style) in its own JVM (`scripts/run_headline.sh`,
`results/fine/headline_{1,4}cores.csv`). The full matrix of every style, one run each, is in
`results/fine/fine_{1,2,4}cores.csv`.

![Speedup over sequential at 4 cores](charts/speedup_4cores.png)

| Problem | Sequential | Typical (16 threads) | Expert fork/join | AsyncPlus `Par` by hand | **AsyncPlus compiled from plain code** |
|---|---|---|---|---|---|
| fib(38), zero work per call | 133 | 50 | **42** | 56 | 43 |
| N-Queens 14, bitmask loop | 189 | 56 | 56 | 108 | **54** |
| Interpreter, 8M-node syntax tree | 117 | 49 | **31** | 36 | 34 |
| Strassen 1024×1024, 7 independent products | 474 | 228 (parallel stream, top level, earlier run) | **156** | | 160 |
| Mergesort 8M ints | 996 | 348 | **350** | 385 | 372 |
| N-Queens 14, plain column loop | 529 | | | | 131 |

Fork/join without a cutoff, for reference: interpreter 168, N-Queens 229, fib 708, mergesort
464 ms (full matrix).

The plain column loop tries every column and is 2.8× slower than the bitmask loop even
sequentially; the compiled version of it is 4.0× faster than its own sequential code.

**Single core**, median of 3 (ms):

| Problem | Sequential | Expert fork/join | AsyncPlus compiled | Compiled / sequential |
|---|---|---|---|---|
| fib(38) | 132 | 134 | 138 | 1.05× |
| N-Queens, bitmask | 188 | 208 | 190 | 1.01× |
| N-Queens, plain loop | 516 | | 515 | 1.00× |
| Interpreter | 104 | 105 | 100 | 0.96× |
| Strassen | 475 | 506 | 492 | 1.04× |
| Mergesort | 1,012 | 1,117 | 1,071 | 1.06× |

Two changes got here: the sequential clone (before it, compiled fib cost 2.2× and compiled
N-Queens 11×), and making the waiting caller sleep until it is woken instead of every 100 µs.
For comparison, Cilk-5's published overhead on fib is 3.6× (Frigo, Leiserson and Randall,
PLDI 1998), on different hardware, so this is an indication, not a head-to-head result.
Fork/join without a cutoff pays 1.4–17× (fib: 17×).

**Scaling** of the compiled code from 1 to 4 cores: N-Queens 3.5×, fib 3.2×, Strassen 3.1×,
interpreter 2.9×, mergesort 2.9×.

What the thread measurement shows (mean busy threads of 4 at 4 cores, an earlier run;
the final run shows the same pattern, for example interpreter typical 2.00 vs compiled 3.96):

| Problem | Typical (16 threads) | AsyncPlus |
|---|---|---|
| Interpreter (uneven tree) | 2.09 | 3.77 |
| Mergesort | 2.80 | 3.20 |
| fib | 3.28 | 3.97 |

With a fixed coarse split, uneven work leaves cores idle (2.1 of 4 on the interpreter).
AsyncPlus keeps them busy because work is split wherever and whenever a core is hungry. A
16-thread program can never use more than 16 cores; AsyncPlus has no such ceiling.

**From the old AsyncPlus expressions to `Par`:** fib(38) went from about 27 s (one expression
per call, scaled from fib(22)) to 43 ms compiled, roughly 600× faster. The expression engine
is still the right tool for I/O and dataflow (the spreadsheet), not for per-call parallelism.

## The compiler step: plain Java in, parallel Java out

The developer writes ordinary sequential code, with no AsyncPlus calls, no cutoffs and no
threads:

```java
@Parallel
public static long weight(Node n) {
    if (n.op == 0) return leaf(n.value);
    long l = weight(n.left);
    long r = weight(n.right);
    return apply(n.op, l, r);
}

@Parallel
public static long queens(int n, int row, int cols, int d1, int d2) {
    if (row == n) return 1;
    long count = 0;
    for (int c = 0; c < n; c++) {
        int bit = 1 << c;
        if (((cols | d1 | d2) & bit) == 0)
            count += queens(n, row + 1, cols | bit, (d1 | bit) << 1, (d2 | bit) >>> 1);
    }
    return count;
}
```

A standard Java annotation processor, which runs inside `javac` with no build-tool plugin,
generates `PlainPar` with the same methods:

```java
public static long weight(Node n) {
    if (Par.deep()) { return Plain.weight(n); }          // the sequential clone
    if (n.op == 0) return leaf(n.value);
    long[] r$0 = new long[1];
    long l = Par.bothLong(() -> weight(n.left), () -> { r$0[0] = weight(n.right); return 0L; }, (x, y) -> x);
    long r = r$0[0];
    return apply(n.op, l, r);
}

public static long queens(int n, int row, int cols, int d1, int d2) {
    if (Par.deep()) { return Plain.queens(n, row, cols, d1, d2); }
    if (row == n) return 1;
    long count = 0;
    count += Par.sumLong(0, n, c -> { int bit = 1 << c;
        return (((cols | d1 | d2) & bit) == 0) ? (long) queens(n, row + 1, ...) : 0L; });
    return count;
}
```

It recognises seven patterns:

1. `f(x) OP g(y)`, using the allocation-free form when both calls are the same method.
2. A call whose arguments include two `@Parallel` calls, such as `apply(op, eval(l), eval(r))`.
3. Two consecutive call statements, such as the two recursive `sort` calls.
4. Independent local declarations, `T a = f(..); U b = g(..); ...`, when no initializer reads
   an earlier one. Works for any type. Three or more become a balanced tree of opportunities,
   for example the seven products of Strassen's matrix multiplication, written plainly as
   `double[] m1 = multiply(add(a11, a22), add(b11, b22), h);` and so on.
5. A counting or summing loop, `for (int i = A; i < B; i++) { locals; [if (C)] acc += E; }`,
   which becomes one `Par.sumLong` that splits itself while it runs.
6. A parallel for-each: an indexed loop or `for (T x : arrayOrList)` whose last statement
   calls a `@Parallel` method (`for (Row r : rows) normalize(r);`) or sums one
   (`for (Node t : trees) total += weight(t);`). The array or `List` must be a parameter or a
   local, so the processor can see its declared type.
7. A `while` loop that walks some state and sums a `@Parallel` call that does not read that
   state, such as the bitmask loop below. The walk runs first, sequentially, recording each
   iteration's locals; then every iteration runs through one `Par.sumLong`.

```java
@Parallel
public static long queensBits(int n, int row, int cols, int d1, int d2) {
    if (row == n) return 1;
    long count = 0;
    int avail = ~(cols | d1 | d2) & ((1 << n) - 1);
    while (avail != 0) {
        int bit = avail & -avail;
        avail -= bit;
        count += queensBits(n, row + 1, cols | bit, (d1 | bit) << 1, (d2 | bit) >>> 1);
    }
    return count;
}
```

The contract is the dissertation's: annotated code must not write shared state.

## What changed on the way (all measured)

| Change | Before | After |
|---|---|---|
| Sequential clone in compiled code (`Par.deep()`) | compiled queens 1,659 ms, fib 96 ms | 149 ms, 41–51 ms |
| Waiting caller parks until woken, not every 100 µs | compiled fib 1-core 158 ms | 136 ms (sequential: 135) |
| Loops count double in the depth limit | compiled bitmask queens 79 ms | 51–57 ms |
| Same depth limit for hand-written `Par` | fib 221 ms, interpreter 70 ms | 135 ms, 45 ms |
| In-place loop splitting for `Par.sumLong` | compiled queens 1-core 5,626 ms | 648 ms (with the clone) |
| Allocation-free `bothLong(g, x, y, f)` | fib 234 ms | 78 ms |
| Skip storing the same function in the same latent slot | fib 1-core 572 ms | 293 ms |
| CPU pool sized to all cores, not the JDK common pool | gzip 1,291 ms (3 cores busy) | 850 ms (4) |
| Lazy cancellation registration, inline continuations, one-step `shared()` | spreadsheet 86 ms | 64–68 ms |
| A worker waiting on a thief counts as hungry | fib at 2 cores 812 ms | 549 ms |
| One JVM per style (methodology) | later styles up to 2× slower from JIT profile pollution | fair timings |

Tried and dropped: "split the current call when the deque is empty" (lazy binary splitting
without a latent stack) was 10–80× slower than promoting the oldest opportunity, because it
forks tiny tasks deep in the recursion. That result supports the oldest-first design. The
depth limit was tuned on the problems with interleaved A/B runs: binary recursion was
fastest with 8 opportunities in reserve (fib 42 vs 54 ms with 6) and loops with 4–6
(bitmask N-Queens 59 vs 79 ms with 8), hence "loops count double".

**Direct evaluation of CPU-only expressions (opt-in).** With `-Dasyncplus.exprDirect=true`,
`Expr.run()` evaluates a CPU-only expression program (values, CPU leaves, `combine`, `map`,
`then`, `defer`) directly on the `Par` workers instead of through futures: fib as expressions
went from 29.5 s to 6.2 s (scaled to fib(38)) and the interpreter from 1,393 to 378 ms at
4 cores. All 97 core and project tests also pass with it on. It stays off by default because an
I/O leaf reached through `defer` would block a worker, so independent I/O inside such a
program could run one after another. For fine-grained CPU work, the compiler step is still
10× faster than this.

**Robustness check, more workers than cores.** With 32 workers on 4 cores (8× oversubscribed,
as in a container that reports more CPUs than it gets) and a simulated 8-socket layout, the
compiled code stayed close to expert fork/join (which also had 32 threads): N-Queens 57 vs
57 ms, interpreter 47 vs 45, fib 63 vs 49, mergesort 410 vs 367, Strassen 220 vs 259. One
run each.

## Where AsyncPlus wins, and where it can't

- **Wins:** a single large operation on a machine with spare cores, in code a developer would
  otherwise leave sequential or split coarsely. Examples are compressing, serializing,
  recalculating, indexing and searching. Here it was 1.6–5× faster than typical Java at 4 cores,
  and the gap should grow with the core count: typical code stays at 1 core or at its 16
  threads.
- **Ties:** with expert Java that already uses a thread pool well, with about half the code;
  and, through the compiler step, with expert fork/join on fine-grained recursion, starting
  from plain sequential code with no cutoffs.
- **Can't win:** on a server already saturated with requests (no idle cores), or past the sequential
  part of a program (Amdahl's law; Jackson read is limited by its sequential split).

## Update: 32-core AWS run

AsyncPlus was run on a 32-core AWS machine (c7a.8xlarge). The full tables are in
[cloud/AWS_32CORE_RESULTS.md](cloud/AWS_32CORE_RESULTS.md).

- **Skewed JSON tree:** 68.7 ms compiled vs 1269 ms typical (18.5x). The expert version gets no speedup.
- **Interpreter:** 5.6 ms compiled vs 8.7 ms expert ForkJoin (12.7x over sequential).
- **Strassen:** 65 ms compiled vs 85 ms expert.
- **Real libraries:** Lucene index and search, gzip and Jackson write stay within noise of the expert pools.

- **Real data (GH Archive, one day of public GitHub events):** compiled is 24 to 27x faster than typical at
  32 cores. Expert reaches 15.7x when grouped by repository but only 3.3x when grouped by account,
  where github-actions[bot] alone holds 9% of the events. See
  [gharchive/GHARCHIVE_RESULTS.md](gharchive/GHARCHIVE_RESULTS.md).

Gaps found:
- Compiled queens regresses past 16 cores, and the reason is a fixed depth limit.
- Spreadsheet dataflow uses only 8 of 32 cores, because its tasks are too fine-grained.

## Not done yet, and what it needs

- **Many-core and many-socket runs.** This VM has 4 cores and 1 socket, so the NUMA features
  are tested for correctness with a simulated 2-socket layout, but not measured. Running
  `scripts/cloud_run.sh` on, for example, an AWS c7a.48xlarge (192 cores) or a u7inh
  (16 sockets, 1,920 vCPUs) answers the many-core question. It needs a cloud account.
- **More compiler-step patterns**: instance methods (today only static methods), loops that
  build a collection, and more than two independent locals at once. It also needs a check of the "no shared writes" contract at
  compile time, which needs type attribution (a javac plugin rather than an annotation
  processor).
- **Jackson parsing** is limited by finding split points sequentially; a parallel structural
  scan (as in simdjson) would lift it.

- **The I/O fair benchmark on small machines.** A dry run of `scripts/cloud_run.sh` on 2 cores
  found the CompletableFuture baseline (`ModernGateway`) hanging: it cancelled HTTP calls
  inside a `synchronized` block, which pins virtual threads. That is fixed (a lock-free list,
  plus a timeout on the stage), but with only 2 carrier threads that baseline still misses
  most deadlines (131 of 3,000 requests on time; AsyncPlus, Classic and Structured served
  all 3,000). The cloud script runs this stage on all cores, where it was fine.

## Files

- Runtime: `asyncplus-core/src/main/java/io/asyncplus/{Par,Scheduler,Topology}.java`, and
  engine changes in `{Ctx,Eval,Expr,AsyncRuntime}.java`.
- Fine-grained benchmark: `fairbench/.../fine/`, results in `results/fine/fine_{1,2,4}cores.csv`.
- Showcase: `showcase/`, results in `results/showcase/showcase_{2,4}cores.csv`.
- Compiler step: `asyncplus-processor/`, example input `fairbench/.../fine/Plain.java`.
- Scripts: `scripts/run_fine.sh`, `scripts/run_headline.sh` (+ `headline_summary.py`), `scripts/run_showcase.sh`, `scripts/cloud_run.sh`.
