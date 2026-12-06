# Math library benchmarks: AsyncPlus vs standard Java math libraries (4-core local run)

Sparse matrix times sparse matrix (SpGEMM) against EJML, and huge-integer arithmetic against
the JDK's `BigInteger.multiply` and `BigInteger.parallelMultiply`. This is the local 4-core
run of the plan; the 32-core run on AWS has not been done.

**Machine:** cloud container, 4 vCPUs (Intel Xeon @ 2.30 GHz), 15 GB RAM, JDK 21. Every core
count and repeat is its own JVM (`taskset` plus `-XX:ActiveProcessorCount`), and the three
repeats are interleaved across 1, 2 and 4 cores (`scripts/run_math.sh "1 2 4" 3`). Each cell
is the median of the three repeats; each repeat is the median of 3 timed runs after 1
warm-up. All 927 measured runs passed their correctness check.

**Noise warning.** The machine is shared: the sequential time of the same code moves by up to
1.5× between JVMs (for example sequential SpGEMM on `rmat-s16-a45-ordered`: 564 ms in the
1-core JVM, 876 ms in the 4-core one). Ratios between styles in the same JVM are more
trustworthy than speedups across core counts. Differences under about 10% are ties.

## Summary

| Benchmark | AsyncPlus at 4 cores vs | Result |
|---|---|---|
| Sparse multiply, skewed matrices with heavy rows grouped together | EJML multi-threaded | **3.6–5.5× faster** (about half of it is EJML's slower kernel) |
| same | parallel stream over rows | **1.27× faster** |
| same | expert, rows cut by estimated work (best of 3 settings) | tie (0.95–0.97×) |
| Sparse multiply, skewed matrices with rows shuffled | parallel stream / expert | tie (1.02–1.09×) |
| Sparse multiply, even matrices (grids, the control) | parallel stream / expert | tie with the stream, 1.2× faster than the expert |
| One huge multiply (1M to 16M bits) | `BigInteger.parallelMultiply` | 1.28× faster at 1M bits, 1.08× at 4M, 0.92× (8% slower) at 16M |
| same | the same Toom-Cook code with the JDK's fork/join scheme | tie (0.95–1.08×) |
| n! by product tree | best fork/join tree + `parallelMultiply` | tie (0.95–1.00×); 1.16–1.26× faster than a sequential tree calling `parallelMultiply` |
| pi by binary splitting | best fork/join version | tie (0.97–1.03×); 1.25–1.44× faster than a sequential tree calling `parallelMultiply` |

**Reading.** On 4 cores AsyncPlus matches the best expert Java in every case, from plain
sequential code with no tuning knobs, and it clearly beats what a typical developer writes
(EJML's parallel multiply, a parallel stream over skewed rows, or `parallelMultiply` inside a
sequential tree). It does not beat the tuned expert anywhere, and it is 8% slower than the
JDK's own `parallelMultiply` on one 16-million-bit multiply; it ties the same Toom-Cook code
scheduled the JDK's way, so the gap is our arithmetic on the public `BigInteger` API, not the
scheduling. That matches the plan's
expectations; the gaps the plan predicts at 32 cores cannot show on 4.

## Against the plan's pass/fail rules (written for 32 cores; here as a 4-core preview)

- **Sparse multiply, at least 1.5× faster than EJML's parallel version and the parallel stream
  on 3 of 5 skewed matrices: not met.** EJML: met on all 5 (2.3–5.5×). Parallel stream: at most
  1.27×, on the two matrices with grouped heavy rows.
- **Within 20% of the work-balanced expert: met** (0.93–1.09× on skewed matrices).
- **Within 10% on even matrices: met** (1.00–1.03× vs the stream, faster than the expert).
- **`BigInteger` within 15% of `parallelMultiply` on one multiply: met** (1.28×, 1.08× and 0.92×
  at 1M, 4M and 16M bits).
- **At least 1.2× faster than the two-level fork/join on n! or pi: not met.** The two-level
  fork/join tree with `parallelMultiply` is as fast as AsyncPlus on 4 cores.

## What was measured

### Sparse matrix multiply, C = A·A

Gustavson's row-by-row algorithm, two passes (count the entries of each row of C, then fill
them). Styles:

| Style | What it is |
|---|---|
| `SEQUENTIAL` | the plain code (`mathbench/.../sparse/Gustavson.java`) |
| `EJML` | `CommonOps_DSCC.mult`, EJML 0.44.0, one thread |
| `EJML_MT` | `CommonOps_MT_DSCC.mult`: equal blocks of output columns, one per thread, then stitched |
| `PARALLEL_STREAM` | `IntStream.range(0, rows).parallel()` over the same row functions |
| `EXPERT_BALANCED_C1/C4/C16` | rows cut into 1, 4 or 16 chunks per core of equal estimated work (multiply-adds), fork/join |
| `ASYNCPLUS` | the sequential code compiled with `@Parallel`; the compiler turns both row loops into loops that split when a core is idle |

Matrices (generated: the SuiteSparse collection could not be downloaded from this machine):

| Matrix | Rows | Entries | Multiply-adds | Shape |
|---|---|---|---|---|
| `rmat-s16-a25` | 65,536 | 1.0 M | 17 M | even random graph (R-MAT a = 0.25) |
| `rmat-s16-a45` | 65,536 | 1.0 M | 50 M | skewed (a = 0.45), rows shuffled |
| `rmat-s16-a57` | 65,536 | 1.0 M | 158 M | Graph500 skew (a = 0.57), rows shuffled |
| `rmat-s16-a45-ordered` | 65,536 | 1.0 M | 50 M | skewed, heavy rows grouped at the top (as in real matrices stored in id or crawl order) |
| `rmat-s16-a57-ordered` | 65,536 | 1.0 M | 158 M | Graph500 skew, heavy rows grouped |
| `grid2d-700` | 490,000 | 2.4 M | 12 M | 2D 5-point Laplacian (even control) |
| `grid3d-80` | 512,000 | 3.5 M | 25 M | 3D 7-point Laplacian (even control) |

Why the grouped matrices matter: when heavy rows are shuffled, any even split of the rows
gives each core about the same work, so every parallel style ties. When they are grouped, as
in most real matrices, an even split of rows is uneven work: the parallel stream falls 27%
behind and EJML's multi-threaded version barely beats its own single thread (1.17–1.21×).

### Huge integers

| Style | What it is |
|---|---|
| `JDK_MULTIPLY` | `BigInteger.multiply`, one thread |
| `JDK_PARALLEL_MULTIPLY` | `BigInteger.parallelMultiply` (JDK 19+), run in a pool of as many workers as cores |
| `TOOM_SEQUENTIAL` | our Toom-Cook-3 over the public `BigInteger` API (`BigMath.mul`), the JDK multiply below 131,072 bits |
| `TOOM_FORKJOIN` | the same code with the JDK's scheme: the five products forked down to depth log2(cores) |
| `ASYNCPLUS` | the same code compiled with `@Parallel`: the five products are parallel opportunities at every level |
| `SEQ_TREE+X` / `FJ_TREE+X` | n! or pi with the tree run sequentially or as fork/join (16 leaf tasks per core), using multiply X |

For n! and pi the AsyncPlus version is one plain recursive class (`BigMath`): the tree, the
four independent products at each pi node, and the five Toom-Cook products all become
parallel opportunities for one scheduler.

**pi has a large sequential tail.** The binary splitting takes 0.67 s on 4 cores for 1 million
digits, but the final square root and division (`BigInteger.sqrt` and `divide`, one thread in
the JDK) take 29.8 s. The whole computation is therefore almost entirely sequential whatever the
style; only the splitting phase is compared above.

## Library fix found by this benchmark

The first runs ran out of memory in the AsyncPlus style only. Two places in the scheduler
kept references to finished work: a deque slot was not cleared when a thief stole its job,
and slots above the top of a worker's latent stack keep the last closure pushed there (a
deliberate saving of one write per call). In a sparse multiply those closures capture the
gigabyte-sized output arrays, so a finished multiply could keep the previous product alive.
Thieves now clear the slot they take (a compare-and-set, so a slot the owner already reused is
left alone), and a worker that runs out of work with an empty stack clears its latent stack.
Library and fairbench tests still pass.

## Next steps

- The 32-core AWS run, which the plan's pass/fail rules are written for, with the real
  SuiteSparse matrices (web-Google, amazon0601, cit-Patents, wiki-Talk, as-Skitter, plus
  roadNet-CA and a finite-element matrix as controls). Estimated 2–3 hours, about $4–6.
- Splitting inside a single huge row (not needed here: the heaviest row holds 0.23% of the work).

## Full results

Times in ms, median of the repeats (each repeat is itself the median of its timed runs).
Ratios at 4 cores: the style's time divided by AsyncPlus's, so above 1 means AsyncPlus is faster.

### spgemm, rmat-s16-a25

| style | 1 cores | 2 cores | 4 cores | vs AsyncPlus at 4 | check |
|---|---|---|---|---|---|
| SEQUENTIAL | 344 | 229 | 306 | 2.33x | ok |
| EJML | 626 | 618 | 544 | 4.13x | ok |
| EJML_MT | 735 | 528 | 391 | 2.97x | ok |
| PARALLEL_STREAM | 325 | 200 | 134 | 1.02x | ok |
| EXPERT_BALANCED_C1 | 362 | 195 | 127 | 0.97x | ok |
| EXPERT_BALANCED_C4 | 335 | 189 | 123 | 0.93x | ok |
| EXPERT_BALANCED_C16 | 338 | 192 | 124 | 0.94x | ok |
| **ASYNCPLUS** | 349 | 191 | 132 |  | ok |

### spgemm, rmat-s16-a45

| style | 1 cores | 2 cores | 4 cores | vs AsyncPlus at 4 | check |
|---|---|---|---|---|---|
| SEQUENTIAL | 697 | 823 | 789 | 2.68x | ok |
| EJML | 1,472 | 1,759 | 2,073 | 7.05x | ok |
| EJML_MT | 1,644 | 1,557 | 1,212 | 4.12x | ok |
| PARALLEL_STREAM | 604 | 481 | 306 | 1.04x | ok |
| EXPERT_BALANCED_C1 | 600 | 496 | 318 | 1.08x | ok |
| EXPERT_BALANCED_C4 | 574 | 473 | 304 | 1.03x | ok |
| EXPERT_BALANCED_C16 | 620 | 434 | 296 | 1.01x | ok |
| **ASYNCPLUS** | 571 | 450 | 294 |  | ok |

### spgemm, rmat-s16-a57

| style | 1 cores | 2 cores | 4 cores | vs AsyncPlus at 4 | check |
|---|---|---|---|---|---|
| SEQUENTIAL | 1,981 | 2,090 | 2,236 | 2.30x | ok |
| EJML | 2,869 | 4,187 | 4,028 | 4.15x | ok |
| EJML_MT | 3,800 | 3,047 | 2,237 | 2.30x | ok |
| PARALLEL_STREAM | 2,006 | 1,449 | 1,024 | 1.06x | ok |
| EXPERT_BALANCED_C1 | 2,059 | 1,469 | 1,066 | 1.10x | ok |
| EXPERT_BALANCED_C4 | 1,824 | 1,467 | 1,063 | 1.09x | ok |
| EXPERT_BALANCED_C16 | 2,014 | 1,392 | 1,061 | 1.09x | ok |
| **ASYNCPLUS** | 1,829 | 1,315 | 971 |  | ok |

### spgemm, rmat-s16-a45-ordered

| style | 1 cores | 2 cores | 4 cores | vs AsyncPlus at 4 | check |
|---|---|---|---|---|---|
| SEQUENTIAL | 564 | 840 | 876 | 3.30x | ok |
| EJML | 1,291 | 1,854 | 1,753 | 6.61x | ok |
| EJML_MT | 1,736 | 1,472 | 1,454 | 5.48x | ok |
| PARALLEL_STREAM | 734 | 650 | 338 | 1.27x | ok |
| EXPERT_BALANCED_C1 | 730 | 492 | 291 | 1.10x | ok |
| EXPERT_BALANCED_C4 | 549 | 485 | 292 | 1.10x | ok |
| EXPERT_BALANCED_C16 | 708 | 418 | 259 | 0.97x | ok |
| **ASYNCPLUS** | 701 | 357 | 265 |  | ok |

### spgemm, rmat-s16-a57-ordered

| style | 1 cores | 2 cores | 4 cores | vs AsyncPlus at 4 | check |
|---|---|---|---|---|---|
| SEQUENTIAL | 1,803 | 1,891 | 2,054 | 2.10x | ok |
| EJML | 3,032 | 3,703 | 4,092 | 4.18x | ok |
| EJML_MT | 3,570 | 3,139 | 3,502 | 3.58x | ok |
| PARALLEL_STREAM | 1,830 | 1,631 | 1,241 | 1.27x | ok |
| EXPERT_BALANCED_C1 | 1,653 | 1,427 | 964 | 0.98x | ok |
| EXPERT_BALANCED_C4 | 1,746 | 1,341 | 992 | 1.01x | ok |
| EXPERT_BALANCED_C16 | 1,660 | 1,316 | 932 | 0.95x | ok |
| **ASYNCPLUS** | 1,700 | 1,322 | 979 |  | ok |

### spgemm, grid2d-700

| style | 1 cores | 2 cores | 4 cores | vs AsyncPlus at 4 | check |
|---|---|---|---|---|---|
| SEQUENTIAL | 82.4 | 85.8 | 80.6 | 1.72x | ok |
| EJML | 168 | 139 | 146 | 3.12x | ok |
| EJML_MT | 197 | 152 | 125 | 2.65x | ok |
| PARALLEL_STREAM | 78.5 | 66.4 | 46.9 | 1.00x | ok |
| EXPERT_BALANCED_C1 | 90.0 | 70.0 | 56.0 | 1.19x | ok |
| EXPERT_BALANCED_C4 | 91.0 | 69.3 | 56.4 | 1.20x | ok |
| EXPERT_BALANCED_C16 | 91.8 | 69.4 | 55.4 | 1.18x | ok |
| **ASYNCPLUS** | 85.3 | 62.7 | 47.0 |  | ok |

### spgemm, grid3d-80

| style | 1 cores | 2 cores | 4 cores | vs AsyncPlus at 4 | check |
|---|---|---|---|---|---|
| SEQUENTIAL | 145 | 144 | 120 | 1.71x | ok |
| EJML | 320 | 257 | 229 | 3.26x | ok |
| EJML_MT | 378 | 315 | 208 | 2.95x | ok |
| PARALLEL_STREAM | 121 | 105 | 72.2 | 1.03x | ok |
| EXPERT_BALANCED_C1 | 139 | 100 | 88.6 | 1.26x | ok |
| EXPERT_BALANCED_C4 | 130 | 97.8 | 85.9 | 1.22x | ok |
| EXPERT_BALANCED_C16 | 132 | 101 | 88.4 | 1.26x | ok |
| **ASYNCPLUS** | 128 | 98.2 | 70.3 |  | ok |

### bigmul, bits=1048576

| style | 1 cores | 2 cores | 4 cores | vs AsyncPlus at 4 | check |
|---|---|---|---|---|---|
| JDK_MULTIPLY | 64.7 | 39.8 | 34.5 | 2.76x | ok |
| JDK_PARALLEL_MULTIPLY | 64.4 | 36.5 | 16.0 | 1.28x | ok |
| TOOM_SEQUENTIAL | 64.5 | 40.7 | 35.9 | 2.87x | ok |
| TOOM_FORKJOIN | 33.6 | 22.6 | 12.4 | 0.99x | ok |
| **ASYNCPLUS** | 34.3 | 21.9 | 12.5 |  | ok |

### bigmul, bits=4194304

| style | 1 cores | 2 cores | 4 cores | vs AsyncPlus at 4 | check |
|---|---|---|---|---|---|
| JDK_MULTIPLY | 269 | 334 | 314 | 3.02x | ok |
| JDK_PARALLEL_MULTIPLY | 261 | 185 | 112 | 1.08x | ok |
| TOOM_SEQUENTIAL | 297 | 349 | 391 | 3.76x | ok |
| TOOM_FORKJOIN | 303 | 213 | 113 | 1.08x | ok |
| **ASYNCPLUS** | 302 | 191 | 104 |  | ok |

### bigmul, bits=16777216

| style | 1 cores | 2 cores | 4 cores | vs AsyncPlus at 4 | check |
|---|---|---|---|---|---|
| JDK_MULTIPLY | 2,319 | 2,530 | 2,554 | 3.13x | ok |
| JDK_PARALLEL_MULTIPLY | 2,224 | 1,321 | 754 | 0.92x | ok |
| TOOM_SEQUENTIAL | 2,480 | 2,486 | 2,485 | 3.04x | ok |
| TOOM_FORKJOIN | 2,288 | 1,418 | 778 | 0.95x | ok |
| **ASYNCPLUS** | 2,349 | 1,427 | 817 |  | ok |

### factorial, n=200000

| style | 1 cores | 2 cores | 4 cores | vs AsyncPlus at 4 | check |
|---|---|---|---|---|---|
| SEQ_TREE+JDK_MULTIPLY | 224 | 255 | 284 | 2.98x | ok |
| FJ_TREE+JDK_MULTIPLY | 218 | 173 | 150 | 1.57x | ok |
| SEQ_TREE+JDK_PARALLEL_MULTIPLY | 234 | 174 | 120 | 1.26x | ok |
| FJ_TREE+JDK_PARALLEL_MULTIPLY | 250 | 143 | 95.6 | 1.00x | ok |
| SEQ_TREE+TOOM_SEQUENTIAL | 258 | 244 | 313 | 3.28x | ok |
| SEQ_TREE+TOOM_FORKJOIN | 250 | 190 | 131 | 1.37x | ok |
| FJ_TREE+TOOM_FORKJOIN | 258 | 151 | 101 | 1.06x | ok |
| **ASYNCPLUS** | 260 | 163 | 95.5 |  | ok |

### factorial, n=1000000

| style | 1 cores | 2 cores | 4 cores | vs AsyncPlus at 4 | check |
|---|---|---|---|---|---|
| SEQ_TREE+JDK_MULTIPLY | 2,943 | 3,194 | 3,206 | 3.16x | ok |
| FJ_TREE+JDK_MULTIPLY | 2,948 | 2,242 | 1,858 | 1.83x | ok |
| SEQ_TREE+JDK_PARALLEL_MULTIPLY | 2,925 | 1,958 | 1,176 | 1.16x | ok |
| FJ_TREE+JDK_PARALLEL_MULTIPLY | 2,933 | 1,670 | 966 | 0.95x | ok |
| SEQ_TREE+TOOM_SEQUENTIAL | 3,159 | 3,243 | 3,403 | 3.35x | ok |
| SEQ_TREE+TOOM_FORKJOIN | 3,221 | 2,149 | 1,299 | 1.28x | ok |
| FJ_TREE+TOOM_FORKJOIN | 3,225 | 1,903 | 979 | 0.97x | ok |
| **ASYNCPLUS** | 3,157 | 1,867 | 1,014 |  | ok |

### pi_split, digits=1000000

| style | 1 cores | 2 cores | 4 cores | vs AsyncPlus at 4 | check |
|---|---|---|---|---|---|
| SEQ_TREE+JDK_MULTIPLY | 2,143 | 2,334 | 2,360 | 3.54x | ok |
| FJ_TREE+JDK_MULTIPLY | 2,221 | 1,309 | 750 | 1.12x | ok |
| SEQ_TREE+JDK_PARALLEL_MULTIPLY | 2,221 | 1,427 | 961 | 1.44x | ok |
| FJ_TREE+JDK_PARALLEL_MULTIPLY | 2,131 | 1,207 | 699 | 1.05x | ok |
| SEQ_TREE+TOOM_SEQUENTIAL | 2,175 | 2,529 | 2,367 | 3.55x | ok |
| SEQ_TREE+TOOM_FORKJOIN | 2,121 | 1,651 | 1,047 | 1.57x | ok |
| FJ_TREE+TOOM_FORKJOIN | 2,398 | 1,355 | 649 | 0.97x | ok |
| **ASYNCPLUS** | 2,252 | 1,351 | 667 |  | ok |

### pi_split, digits=2000000

| style | 1 cores | 2 cores | 4 cores | vs AsyncPlus at 4 | check |
|---|---|---|---|---|---|
| SEQ_TREE+JDK_MULTIPLY | 6,870 | 6,737 | 7,003 | 3.47x | ok |
| FJ_TREE+JDK_MULTIPLY | 6,455 | 4,399 | 2,113 | 1.05x | ok |
| SEQ_TREE+JDK_PARALLEL_MULTIPLY | 6,838 | 4,403 | 2,527 | 1.25x | ok |
| FJ_TREE+JDK_PARALLEL_MULTIPLY | 6,762 | 3,612 | 2,073 | 1.03x | ok |
| SEQ_TREE+TOOM_SEQUENTIAL | 6,874 | 7,389 | 7,097 | 3.52x | ok |
| SEQ_TREE+TOOM_FORKJOIN | 6,930 | 4,554 | 3,129 | 1.55x | ok |
| FJ_TREE+TOOM_FORKJOIN | 6,561 | 4,016 | 2,076 | 1.03x | ok |
| **ASYNCPLUS** | 7,100 | 3,989 | 2,016 |  | ok |

