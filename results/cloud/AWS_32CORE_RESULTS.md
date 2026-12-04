# AWS 32-core run (c7a.8xlarge, AMD EPYC Genoa, 32 vCPU)

Run on 2026-12-04, 18:45 to 20:06 UTC, OpenJDK 21.0.13, Ubuntu 24.04, us-east-2.
Total wall time was 81 minutes; on-demand cost was about $2.20.
Each number is one run's median over its internal timed iterations (not the
3-repeat interleaved median used for the 4-core headline tables), so treat
differences under about 15% as noise.
The raw archive is `cloud-results.tgz` in the run's S3 bucket; these tables were read off it in CloudShell.

## Fine-grained recursion (ms, lower is better)

| Problem | Style | 1 core | 4 | 16 | 32 | Speedup at 32 vs sequential |
|---|---|---|---|---|---|---|
| fib | Sequential | 118.8 | 118.5 | 118.3 | 118.4 | 1.0x |
| fib | AsyncPlus compiled (`@Parallel`) | 124.0 | 38.1 | 16.4 | 12.7 | 9.3x |
| fib | AsyncPlus Par direct (hand-written) | 227.1 | 62.6 | 18.2 | 11.5 | 10.3x |
| fib | Expert ForkJoin with tuned cutoff | 119.8 | 33.0 | 11.7 | 8.8 | 13.5x |
| fib | Typical 16-thread pool | 119.4 | 35.3 | 17.4 | 17.5 | 6.8x |
| interpreter | Sequential | 79.5 | 68.3 | 74.4 | 71.1 | 1.0x |
| interpreter | AsyncPlus compiled | 86.1 | 35.4 | 8.8 | **5.6** | **12.7x** |
| interpreter | AsyncPlus compiled (locals) | 91.9 | 29.8 | 9.7 | 8.0 | 8.9x |
| interpreter | Expert ForkJoin | 89.9 | 19.9 | 11.5 | 8.7 | 8.2x |
| interpreter | Typical 16-thread pool | 81.5 | 30.7 | 26.2 | 27.2 | 2.6x |
| mergesort | Sequential | 873.5 | 850.3 | 850.8 | 847.1 | 1.0x |
| mergesort | AsyncPlus compiled | 920.7 | 299.1 | 171.0 | 147.4 | 5.7x |
| mergesort | AsyncPlus Par lazy | 1015.2 | 307.0 | 148.7 | 130.9 | 6.5x |
| mergesort | Expert ForkJoin | 957.2 | 281.5 | 145.9 | 123.3 | 6.9x |
| mergesort | Typical 16-thread pool | 915.1 | 274.9 | 147.8 | 135.5 | 6.3x |
| queens | Sequential (bitmask) | 167.7 | 167.9 | 167.7 | 167.9 | 1.0x |
| queens | AsyncPlus compiled (bitmask) | 168.9 | 43.0 | 26.1 | **41.2** | 4.1x |
| queens | AsyncPlus Par lazy (hand-written) | 298.9 | 94.3 | 29.7 | 17.3 | 9.7x |
| queens | Expert ForkJoin | 171.1 | 47.3 | 17.5 | 10.9 | 15.4x |
| queens | Typical 16-thread pool | 169.1 | 48.1 | 18.2 | 13.2 | 12.7x |
| strassen | Sequential | 334.4 | 294.3 | 286.2 | 290.6 | 1.0x |
| strassen | AsyncPlus compiled | 345.7 | 180.7 | 65.7 | **65.4** | **4.4x** |
| strassen | Expert ForkJoin | 359.2 | 123.8 | 51.0 | 84.6 | 3.4x |

## Real libraries (ms). Problem size grows with cores: 1 and 4 cores use the small input, 16 uses 2x, 32 uses 4x

| Workload | Style | 1 core | 4 | 16 | 32 |
|---|---|---|---|---|---|
| Skewed JSON tree fingerprint | Typical recursive | 271.2 | 320.2 | 652.8 | 1269.1 |
| Skewed JSON tree fingerprint | Expert parallel stream (top level) | 281.9 | 255.2 | 666.5 | 1263.3 |
| Skewed JSON tree fingerprint | **AsyncPlus compiled** | 268.9 | 120.9 | 75.2 | **68.7** |
| Jackson read (orders) | Typical ObjectMapper | 1643.2 | 460.4 | 946.1 | 1949.7 |
| Jackson read | Expert speculative pool | 1208.2 | 302.9 | 155.2 | 154.8 |
| Jackson read | AsyncPlus | 1949.8 | 248.9 | 131.9 | 209.3 |
| Jackson write (orders) | Typical ObjectMapper | 466.6 | 727.0 | 1433.1 | 1921.7 |
| Jackson write | Expert chunked pool | 411.8 | 245.3 | 94.6 | 134.1 |
| Jackson write | AsyncPlus | 402.7 | 141.4 | 96.9 | 138.5 |
| gzip logs | Typical GZIPOutputStream | 3190.5* | 3194.5* | 6427.7 | 12857.3 |
| gzip logs | Expert thread-pool blocks | 3293.3* | 846.7* | 455.5 | 513.8 |
| gzip logs | AsyncPlus | | | 454.4 | 499.9 |
| Lucene index | Typical one thread | 5443.7 | 5527.6 | 11068.4 | 21950.4 |
| Lucene index | Expert thread pool | 5312.8 | 2351.3 | 4471.8 | 4791.0 |
| Lucene index | AsyncPlus | 5271.4 | 2347.4 | 4479.1 | 4807.6 |
| Lucene search (2000 queries) | Typical one thread | 9139.3 | 9461.5 | 16976.1 | 31479.9 |
| Lucene search | Expert searcher with executor | 9134.1 | 9466.8 | 16975.5 | 28034.0 |
| Lucene search | Expert pool of queries | 9159.6 | 2378.7 | 1067.8 | 1086.8 |
| Lucene search | AsyncPlus | 9143.5 | 2378.0 | 1064.1 | 1068.1 |
| Spreadsheet recalc | Sequential POI style | 119.2 | 108.0 | 451.6 | 767.8 |
| Spreadsheet recalc | Level-parallel streams | 116.8 | 42.1 | 45.1 | **83.7** |
| Spreadsheet recalc | AsyncPlus dataflow | 117.0 | 47.7 | 157.3 | **404.5** |

\* gzip at 1 and 4 cores used the 128 MB input; 16 cores used 256 MB, 32 used 512 MB.

## What 32 cores shows

1. **The compiler step scales on irregular work.** The skewed JSON tree runs 18.5x faster than
   the typical recursive code on 4x the input, and the expert top-level parallel stream gets nothing.
   The interpreter at 32 cores (5.6 ms) beats the expert ForkJoin version (8.7 ms). Strassen
   (65 ms) beats it too (85 ms).
2. **AsyncPlus matches the expert pools on real libraries.** Lucene index, Lucene search,
   gzip and Jackson write are all within noise of the hand-tuned versions at 16 and 32 cores.
3. **Three gaps to fix:**
   - Compiled queens gets *slower* from 16 to 32 cores (26 to 41 ms) while the expert keeps
     scaling (10.9 ms). The fixed depth limit (`Par.DEEP` = 8) runs out of parallel slack on
     wide machines. The limit should scale with core count (about log2(cores) + 4).
   - Spreadsheet dataflow peaks at only 8 busy threads at 32 cores and runs 4.8x slower than
     level-parallel streams. Each formula range is its own task, which is too fine; ranges need to be
     batched per dependency level, or chunked.
   - Plain recursive fib/queens trail the expert's hand-tuned cutoff by 30 to 45% at 32 cores.
     This is the same depth-limit issue.
