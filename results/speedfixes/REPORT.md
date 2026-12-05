# Five library speed fixes: what changed and what it measured at 4 cores

**Question.** Do the five library fixes proposed after the code review make AsyncPlus faster, and
where?

**Setup.** One 4-vCPU cloud container (shared host, JDK 21). Every measurement ran in its own
JVM, pinned to CPUs 0–3. The old code (`base`, the game-benchmark branch at `d81b570`) and the
new code (`new`) were interleaved, so a slow minute hits both alike.
`base-direct` is the old code with its opt-in `-Dasyncplus.exprDirect=true`. Tables show the
median of 3 repeats (`scripts/run_speedfixes.sh 4 3`, summarised by
`scripts/speedfixes_summary.py`).

**Noise.** This machine is noisy. Identical code differed by up to 12% between runs here: the
compiled interpreter took 44.8 ms as `base` and 50.2 ms as `base-direct`, and the compiled code
is the same in both. The two most
doubtful rows were re-run 8 times, interleaved (`ab_final_4cores.csv`). Treat differences under
about 10% as noise.

## Results

| What | base | new | Change |
|---|---|---|---|
| fib(27) written as expressions (`ExprBench`) | 63.2 ms | 8.8 ms | **7.2× faster** |
| Interpreter, 2^18 leaves, as expressions | 81.9 ms | 9.3 ms | **8.8× faster** |
| FineBench expression rows (tiny fib(22), 7 runs, scaled) | 26.1 s / 1,279 ms | 14.0 s / 582 ms | 1.9× / 2.2× |
| Bank, Limiter version (`SharedStateBench`) | 886 ms | 670 ms | **1.32× faster** |
| Bank, Atomic version | 612 ms | 450 ms | **1.36× faster** |
| Bank, parFor version | 204 ms | 219 ms | same (noise) |
| 64 CPU leaves in `sum` | 7.1 ms | 6.6 ms | same |
| 32 independent 5 ms I/O calls inside a direct program | 5.5 ms | 5.8 ms | still overlap |
| Game frame, 50k agents, mean / p99 | 36.6 / 52.1 ms | 36.9 / 52.5 ms | same |
| Compiled N-Queens, 8 runs | 167.3 ms | 168.0 ms | same |
| Compiled fib / interpreter | 64.1 / 44.8 ms | 65.6 / 51.3 ms | same (noise, see above) |
| Hand-written `Par` fib, 8 runs | 71.5 ms | 77.1 ms | 8% slower, within noise |

Full tables: [`summary_4cores.md`](summary_4cores.md). Raw CSVs are in this folder.

## What each fix did

1. **Expressions run directly by default.** Before, `Expr.run()` went through
   `CompletableFuture`s unless `-Dasyncplus.exprDirect=true` was set. The opt-in was off because
   an I/O leaf blocked a worker. Two changes made it safe to turn on:
   - Before a worker waits on I/O, it hands every pending parallel opportunity (and every loop's
     remaining iterations) to the deque. It then runs other jobs until the I/O completes, so
     independent I/O still overlaps (5.8 ms for 32 × 5 ms calls).
   - When one side of a direct `combine` or `parList` fails, the other side is cancelled, so an
     I/O leaf on that side is interrupted, as on the future-based path.

   `combine` with 3 to 6 inputs, `parList`, `sum`, `reduce`, `seq`, `seqList`, `seqAll`,
   `ifThen`, `match`, `let`, `read` and `scope` gained direct paths. `parList` runs as one
   self-splitting loop. The new path is still 10–35% slower than the old opt-in on pure-CPU
   programs, a cost of keeping failures and cancellation correct. Expressions are now 7–9×
   faster than before by default. `-Dasyncplus.exprDirect=false` brings back the old behaviour.
2. **CPU leaves share the `Par` workers.** `Async.compute` leaves no longer go to a second
   ForkJoinPool, and they register no cancel hook: cancellation is checked when a leaf starts.
   Contexts create their hook set and parent hook only when needed. The bank problem, a
   CPU leaf per transfer, got 1.3× faster.
3. **Faster hand-out of work to idle workers.** A worker checks for hungry workers about every
   1 µs of work (`-Dasyncplus.checkNanos`), not every 32 calls. That means once per iteration
   when iterations are slow, and up to 1,024 calls apart when calls are tiny. A loop is
   split into one piece per hungry worker at once, not halved one round at a time. This also
   fixed `parList` over coarse leaves, which spread too slowly in the first try. At 4 cores the
   game frame did not change. The 32-core ramp-up this targets has not been measured yet.
4. **Idle workers sleep until new work wakes them.** The old 500 µs timed park, the O(n)
   parked-queue removal and the yield loop of waiting workers are gone. Above 8 workers, at most
   half spin (as in Go's runtime) and waiting workers sleep. On small machines every idle worker
   keeps spinning: a 5-repeat A/B at 4 cores showed the cap and sleeping cost 15–20% on
   fine-grained recursion through slower wake-ups (`ab_spin_4cores.csv`,
   `ab_settings_4cores.csv`). The settings are `-Dasyncplus.minSpinners`,
   `-Dasyncplus.spinShare` and `-Dasyncplus.joinSleep`. This fix targets the 2.5 extra cores
   AsyncPlus used at 32 cores, which needs the 32-core run to confirm.
5. **Lock-free deque and leapfrogging.** Workers use a Chase–Lev deque (one CAS per steal; no
   monitor). A worker waiting for a stolen task first takes work from the thief. "Steal half"
   was dropped: under the LAZY policy a deque rarely holds more than one task, so there is
   nothing to take half of.

## Found on the way

- On the old branch, `FairTest.bankConservesMoney` hung for over 15 minutes in one run, with
  all `Par` workers idle and the main thread waiting on `Expr.run`. With the new code it passes
  every time (FairTest, 42 tests, 83–85 s).
- The first version of fix 1 started some I/O calls 5–15 ms late. A loop too short to split
  for a hungry worker was skipped when the worker handed off work before blocking. Fixed: the
  hand-off now covers every running loop.

## Not shown yet

- The fixes meant for many cores (3, 4 and 5) need the 32-core AWS run to show their effect.
  `scripts/run_speedfixes.sh 32 3` runs the same comparison there. At 4 cores they cost
  nothing measurable on compiled code and the game frame.
