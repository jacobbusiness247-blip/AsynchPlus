Fine-grained (ms, median of repeats; ratio > 1 means new is faster)

| case | base | base-direct | new | new vs base |
|---|---|---|---|---|
| fib ASYNCPLUS_COMPILED | 64.1 | 57.2 | 65.6 | 0.98x |
| fib ASYNCPLUS_EXPR_SCALED | 26108.8 | 7724.9 | 13966.2 | 1.87x |
| fib ASYNCPLUS_PAR_DIRECT | 66.5 | 64.5 | 82.1 | 0.81x |
| interpreter ASYNCPLUS_COMPILED | 44.8 | 50.2 | 51.3 | 0.87x |
| interpreter ASYNCPLUS_EXPR_SCALED | 1279.2 | 439.0 | 582.0 | 2.20x |
| interpreter ASYNCPLUS_PAR_DIRECT | 48.9 | 44.9 | 45.7 | 1.07x |
| queens ASYNCPLUS_COMPILED | 168.3 | 169.8 | 176.5 | 0.95x |

Expression layer, ExprBench (ms)

| case | base | base-direct | new | new vs base |
|---|---|---|---|---|
| 32 overlapping 5ms I/O calls | 5.5 | 5.6 | 5.8 | 0.96x |
| 64 CPU leaves | 7.1 | 7.0 | 6.6 | 1.07x |
| fib(27) | 63.2 | 6.5 | 8.8 | 7.23x |
| interpreter(2^18 leaves) | 81.9 | 8.1 | 9.3 | 8.81x |

Game frame, 50,000 agents (ms per frame; busy cores)

mean_ms
| case | base | new | new vs base |
|---|---|---|---|
| asyncplus | 36.6 | 36.9 | 0.99x |
| expert-jobsystem | 39.5 | 40.8 | 0.97x |

p99_ms
| case | base | new | new vs base |
|---|---|---|---|
| asyncplus | 52.1 | 52.5 | 0.99x |
| expert-jobsystem | 58.6 | 59.0 | 0.99x |

busy_cores
| case | base | new | new vs base |
|---|---|---|---|
| asyncplus | 3.9 | 3.9 | 1.00x |
| expert-jobsystem | 3.5 | 3.5 | 1.00x |

Bank, SharedStateBench (ms per run)

| case | base | new | new vs base |
|---|---|---|---|
| ASYNCPLUS_ATOMIC | 611.7 | 449.8 | 1.36x |
| ASYNCPLUS_LIMITER | 885.7 | 670.4 | 1.32x |
| ASYNCPLUS_PARFOR | 203.8 | 219.4 | 0.93x |

