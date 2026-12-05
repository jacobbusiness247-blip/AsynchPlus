# Five library speed fixes at 16 and 32 cores (AWS c7a.8xlarge)

One c7a.8xlarge (32 vCPUs, AMD EPYC, no SMT) in us-east-2, launched with
`scripts/aws_launch_speedfixes.sh` on 2026-12-05. It ran `scripts/run_speedfixes.sh 16 3` and
`32 3`. Medians of 3 interleaved repeats, from `scripts/speedfixes_summary.py`. A ratio above 1
means the new code is faster. The raw CSVs are in the run's S3 bucket
(`asyncplus-results-360149764297-1796455966`). They were summarised in CloudShell, so only these
tables were copied here.

## 32 cores

| case | base | base-direct | new | new vs base |
|---|---|---|---|---|
| fib, compiled | 12.5 | 13.7 | 12.0 | 1.04x |
| fib, hand-written Par | 10.6 | 10.7 | 13.8 | **0.77x** |
| fib, expressions (FineBench, scaled) | 17,670 | 2,486 | 11,190 | 1.58x |
| interpreter, compiled | 5.5 | 8.0 | 10.8 | **0.51x** |
| interpreter, hand-written Par | 7.7 | 7.4 | 12.3 | **0.63x** |
| interpreter, expressions (FineBench, scaled) | 1,026 | 158 | 588 | 1.74x |
| N-Queens, compiled | 96.9 | 105.2 | 39.9 | **2.43x** |
| ExprBench fib(27) | 44.0 | 2.4 | 2.2 | **20.0x** |
| ExprBench interpreter (2^18 leaves) | 54.9 | 1.9 | 2.1 | **26.5x** |
| ExprBench 64 CPU leaves | 1.2 | 1.4 | 1.4 | 0.86x |
| ExprBench 32 overlapping 5 ms I/O calls | 5.3 | 5.2 | 5.5 | 0.95x |
| Game frame mean, 50k agents | 5.8 | | 5.5 | 1.05x |
| Game frame p99 | 9.0 | | 10.1 | **0.89x** |
| Game busy cores | 26.5 | | 28.3 | (more CPU used) |
| Expert job system frame mean (control) | 5.7 | | 5.7 | 1.00x |
| Bank, Atomic | 256.5 | | 170.1 | **1.51x** |
| Bank, Limiter | 402.5 | | 318.8 | **1.26x** |
| Bank, parFor | 25.8 | | 30.6 | 0.84x |

## 16 cores

| case | base | base-direct | new | new vs base |
|---|---|---|---|---|
| fib, compiled | 16.1 | 16.7 | 14.0 | 1.15x |
| fib, hand-written Par | 17.8 | 17.5 | 18.2 | 0.98x |
| fib, expressions (scaled) | 24,351 | 1,195 | 10,207 | 2.39x |
| interpreter, compiled | 9.1 | 9.1 | 10.6 | 0.86x |
| interpreter, hand-written Par | 7.9 | 8.2 | 12.6 | **0.63x** |
| interpreter, expressions (scaled) | 912 | 134 | 181 | 5.04x |
| N-Queens, compiled | 61.7 | 61.7 | 39.2 | **1.57x** |
| ExprBench fib(27) | 44.1 | 2.3 | 4.1 | **10.7x** |
| ExprBench interpreter | 57.6 | 2.0 | 2.4 | **23.6x** |
| ExprBench 64 CPU leaves | 1.8 | 2.1 | 2.0 | 0.89x |
| ExprBench 32 overlapping I/O calls | 5.2 | 5.2 | 5.5 | 0.95x |
| Game frame mean / p99 | 9.1 / 12.3 | | 8.8 / 12.2 | 1.04x / 1.01x |
| Bank, Atomic / Limiter / parFor | 128.7 / 241.9 / 47.0 | | 101.7 / 212.1 / 53.4 | 1.27x / 1.14x / 0.88x |

## Reading

- **Wins grow with cores.** Expressions are 20–26× faster at 32 cores, against 7–9× at 4.
  Compiled N-Queens is 2.4× faster: its loop now splits into one piece per idle worker at once.
  The bank problem is 1.3–1.5× faster.
- **Regressions on uneven recursion.** The interpreter got slower at 16 and 32 cores:
  0.51× compiled and 0.63× with hand-written `Par` at 32. Hand-written `Par` fib got 0.77× at
  32. At 32 cores the game frame's p99 got worse (10.1 vs 9.0 ms), and AsyncPlus used more CPU,
  not less (28.3 vs 26.5 busy cores).
  The prime suspects are the settings that switch on only above 8 workers: waiting workers
  sleeping (`asyncplus.joinSleep`) and the cap on spinning workers. Wake-up latency on a
  join-heavy, uneven tree fits the pattern. Neither setting has been isolated yet. A follow-up
  run with `-Dasyncplus.joinSleep=false` and `-Dasyncplus.minSpinners=64` would settle it.
