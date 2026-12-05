# Game-engine frame benchmark: a skewed open-world crowd

**Question.** In a crowded open-world frame, can AsyncPlus keep every core busy and finish frames
inside the 16.7 ms budget (60 fps) better than the job systems Java game code uses today?

**Setup.** `gamebench/`. A 50,000-agent world in which 3 moving hot spots (battles, crowded city
blocks) hold 70% of the agents, and the rest wander the map. Each frame runs four systems over
every agent, in order: AI (nearest-8 neighbours, scoring 8 headings), A* pathfinding on a 64×64
grid with walls (each agent replans about once a second), physics (separation, integration, wall
collision) and animation. AI and physics cost grows with local crowding, so an agent in a hot
spot costs many times more than a lone wanderer. The 20,000-agent scene keeps the same density on
a smaller map. All engines call the same game functions (`Systems.java`) and produce
bit-identical frames, which `EnginesAgreeTest` checks.

| engine | what it is |
|---|---|
| `sequential` | the plain loops, one thread |
| `typical-fixed-regions` | fixed thread pool, map split into one vertical strip per core, a barrier after each system |
| `expert-jobsystem` | Unity C# Job System design: work-stealing pool, each system a parallel-for job with batch size 64, systems chained by job handles |
| `artemis` | Artemis-odb 2.3.0 (a real Java ECS used with libGDX), as shipped: systems process entities one by one on the game thread |
| `artemis-asyncplus` | the same Artemis-odb world and systems; only each system's entity loop is replaced by an AsyncPlus `Par` loop |
| `asyncplus` | the plain loops of `Systems.java` marked `@Parallel` and compiled to `SystemsPar` |

Each (engine, scene, repeat) ran in its own JVM, pinned to the first *n* CPUs, with 200 warm-up
frames then 600 measured frames. Tables show the median of the repeats. "Busy cores" is process
CPU time divided by wall time.

**Machine and noise.** A 4-vCPU cloud container (shared host), JDK 21. Runs at 4 cores were
repeated 3 times, the 1- and 2-core runs once. Repeats differed by up to 8% in mean frame
time and more in missed-frame counts, so treat differences under about 8% as noise.
A second run on an AWS c7a.8xlarge (32 vCPUs) covered 8, 16 and 32 cores and a 400,000-agent
scene: see [`aws-c7a-8xlarge.md`](aws-c7a-8xlarge.md) and the 32-core findings below.

## Findings

1. **AsyncPlus vs typical code: 2.2× faster frames at 4 cores** (36 vs 81 ms at 50k agents; 14 vs
   30 ms at 20k). The region-split job system kept only 1.7 of 4 cores busy, because the strips
   holding hot spots take much longer than the empty ones.
2. **AsyncPlus vs the expert, Unity-style job system: about 10–15% faster, not 2×.** Mean frame
   time was 36 vs 40 ms (50k) and 14.1 vs 16.4 ms (20k), with 3.87 vs 3.54 busy cores. A
   work-stealing pool with small batches already handles this skew well, and the gap comes from
   lower scheduling overhead and no idle time between batches. At 2 cores (one run) the expert
   job system was slightly ahead, 69 vs 72 ms, which is within the noise.
3. **That 10–15% matters most near the frame budget.** In the 20,000-agent scene the expert job
   system averaged 16.4 ms and missed 253 of 600 frames (median of 3), while AsyncPlus missed 48
   and Artemis+AsyncPlus 40. Typical code missed all 600.
4. **Real ECS, scheduler swapped: 3.6× faster with 15 lines.** Artemis-odb as shipped runs at the
   sequential speed (137 ms at 50k). Replacing only its entity loop with an AsyncPlus loop gave
   37 ms, as fast as the hand-built expert job system, with no change to the game code or the
   ECS.
5. **Code size.** For the same game code, scheduling took 66 lines for the typical engine, 56 for
   the expert job system (pool, parallel-for task, batch size, job-handle chain), 15 for the
   Artemis swap, and for AsyncPlus 8 `@Parallel` annotations plus a 23-line engine class that
   calls the generated passes (`scripts/game_metrics.py`).
6. **The low-priority AI budget did not change the picture.** With the AI of agents far from the
   camera skipped after 10 ms of the frame, every parallel engine shed about half of that work and
   frames got 7–22% faster, but none came near 16 ms at 50k agents on 4 cores. The deadline is a
   cooperative per-agent check in all engines: `Expr.timeout` cannot interrupt CPU work running on
   `Par` workers, so AsyncPlus has no built-in advantage here yet. A `Par`-level deadline is
   possible future work in the library.

## 32-core findings (AWS c7a.8xlarge)

7. **Typical code falls further behind with more cores.** At 32 cores AsyncPlus averaged 5.5 ms
   per frame for 50,000 agents against 21.7 ms for the region-split engine (3.9×), which still
   missed 278 of 600 frames while AsyncPlus missed 1. The region engine kept only 5.4 of 32 cores
   busy. At 400,000 agents the gap was 4.0× (31 vs 124 ms).
8. **Artemis-odb, scheduler swapped: about 20× at 32 cores** (113 ms as shipped vs 5.7 ms), from
   the same 15-line change.
9. **Against the expert job system the gap did not widen; it stayed small.** At 50,000 agents the
   two were tied at 16 and 32 cores (8.7 vs 9.6 ms, 5.5 vs 5.5 ms). AsyncPlus was ahead at
   8 cores (15.2 vs 17.2 ms, 241 vs 315 missed frames) and on the big scene by 5–9% at every core
   count (31.0 vs 32.6 ms at 32 cores). At 32 cores AsyncPlus's p99 was worse (8.9 vs 7.2 ms)
   and it used about 2.5 more cores' worth of CPU for the same frame time, which points to time
   spent looking for work.
10. **Shedding low-priority AI helped most on the big scene**, where AsyncPlus, finishing AI
    sooner, had to drop less of it than the expert job system (42% vs 52% at 32 cores, 56% vs
    74% at 16).

## What this does and does not show

- It supports the hypothesis against typical Java game code (2.2×) and against Artemis-odb as
  shipped (3.6×), and shows a small but real lead over an expert job system that matters at the
  frame-budget edge.
- It does not show a 2× lead over expert code on this workload, at 4 cores or at 32. Against a
  well-built work-stealing job system the result is a tie to a 15% lead, with the lead largest
  when cores are few relative to the work.
- The scene is a simulation written for this test, not a shipped game, and the GC and JIT are in
  every frame time, as they would be in a Java game.

## Results

### 20,000 agents, low-priority AI budget off

| cores | engine | runs | mean ms | p99 ms | missed 16 ms frames (of 600) | busy cores |
|---|---|---|---|---|---|---|
| 1 | sequential | 1 | 48.6 | 71.6 | 600 | 0.99 |
| 2 | typical-fixed-regions | 1 | 32.7 | 50.9 | 600 | 1.55 |
| 2 | expert-jobsystem | 1 | 26.5 | 38.4 | 600 | 1.90 |
| 2 | artemis | 1 | 49.2 | 63.9 | 600 | 0.99 |
| 2 | artemis-asyncplus | 1 | 26.1 | 35.6 | 600 | 1.97 |
| 2 | asyncplus | 1 | 25.7 | 34.2 | 600 | 1.96 |
| 4 | typical-fixed-regions | 3 | 30.3 | 48.5 | 600 | 1.73 |
| 4 | expert-jobsystem | 3 | 16.4 | 23.9 | 253 | 3.29 |
| 4 | artemis | 3 | 49.6 | 68.4 | 600 | 0.99 |
| 4 | artemis-asyncplus | 3 | 14.0 | 19.1 | 40 | 3.84 |
| 4 | asyncplus | 3 | 14.1 | 20.2 | 48 | 3.84 |

### 50,000 agents, low-priority AI budget off

| cores | engine | runs | mean ms | p99 ms | missed 16 ms frames (of 600) | busy cores |
|---|---|---|---|---|---|---|
| 1 | sequential | 1 | 137.1 | 190.6 | 600 | 0.99 |
| 2 | typical-fixed-regions | 1 | 86.4 | 131.4 | 600 | 1.57 |
| 2 | expert-jobsystem | 1 | 68.9 | 94.5 | 600 | 1.94 |
| 2 | artemis | 1 | 136.5 | 190.6 | 600 | 0.99 |
| 2 | artemis-asyncplus | 1 | 71.9 | 100.1 | 600 | 1.96 |
| 2 | asyncplus | 1 | 72.2 | 105.4 | 600 | 1.95 |
| 4 | typical-fixed-regions | 3 | 80.7 | 123.8 | 600 | 1.72 |
| 4 | expert-jobsystem | 3 | 39.6 | 54.3 | 600 | 3.54 |
| 4 | artemis | 3 | 136.7 | 195.8 | 600 | 0.99 |
| 4 | artemis-asyncplus | 3 | 37.2 | 51.2 | 600 | 3.86 |
| 4 | asyncplus | 3 | 36.2 | 50.9 | 600 | 3.87 |

### 50,000 agents, low-priority AI budget on (shed after 10 ms)

| cores | engine | runs | mean ms | p99 ms | missed 16 ms frames (of 600) | busy cores | low-priority AI shed |
|---|---|---|---|---|---|---|---|
| 2 | typical-fixed-regions | 1 | 66.6 | 105.4 | 600 | 1.67 | 86% |
| 2 | expert-jobsystem | 1 | 59.9 | 83.1 | 600 | 1.92 | 91% |
| 2 | artemis | 1 | 109.0 | 150.9 | 600 | 0.99 | 94% |
| 2 | artemis-asyncplus | 1 | 56.8 | 77.5 | 600 | 1.96 | 90% |
| 2 | asyncplus | 1 | 55.4 | 73.7 | 600 | 1.95 | 90% |
| 4 | typical-fixed-regions | 3 | 62.9 | 83.3 | 600 | 1.88 | 53% |
| 4 | expert-jobsystem | 3 | 36.2 | 50.4 | 600 | 3.47 | 58% |
| 4 | artemis | 3 | 108.9 | 156.8 | 600 | 0.99 | 94% |
| 4 | artemis-asyncplus | 3 | 33.8 | 49.8 | 600 | 3.77 | 49% |
| 4 | asyncplus | 3 | 33.5 | 46.2 | 600 | 3.76 | 51% |

### Scheduling code

```
implementation,scheduling_loc,concurrency_constructs
sequential,13,
typical-fixed-regions,66,ExecutorServicex1 Futurex2
expert-jobsystem,56,ForkJoinPoolx2 RecursiveActionx1 CompletableFuturex7 invokeAllx1 BATCHx5
artemis (systems + world setup),73,Artemis-odb ECS
artemis-asyncplus (scheduler swap only),15,Par.runx1 Par.sumLongx1
asyncplus (engine + @Parallel annotations),31,Par.runx1 @Parallelx8 (4 loops + the 4 per-agent functions they call)
```

## Round 2: speed changes (4 cores, local)

Requested changes, each added on top of the previous ones and measured separately
(`scripts/run_game_opt.sh`, 3 runs each, medians). Changes 2–4 are in the shared world and game
code, so the expert job system gets them too. Frames stay bit-identical: `EnginesAgreeTest` checks
every engine, sorted and unsorted, with and without scratch reuse. The vector kernels add floats in
a different order, so they are checked against the sequential vector run.

What each change is:
1. **Fused frame.** `Systems.fusedPass` runs one `@Parallel` loop in which each agent does AI,
   path, physics, animation and its next-frame goal check back to back. This is the per-agent
   dependency graph: an agent's later steps read only its own outputs and last frame's state, so
   they need no barrier. Overlapping the next frame further is not possible without changing
   results, because the next frame's spatial grid needs every agent's new position. For fairness
   there is also `expert-fused`, the same fusion written by hand as one ForkJoin parallel-for.
2. **Sorted layout.** The data was already struct-of-arrays. Each frame the agents are now permuted
   into grid-cell order, so a cell's agents are contiguous in memory. Agents keep a stable id, and
   a cell's neighbours are visited in id order, so sorting does not change a single bit.
3. **No per-agent allocation.** The AI's neighbour buffers are per-thread scratch instead of five
   new arrays per agent.
4. **Vector API.** The AI neighbour scan and the physics separation loop use
   `jdk.incubator.vector` over the contiguous cell ranges.
5. **Scheduler settings** in `asyncplus-core`, all opt-in so other benchmarks are unchanged:
   `-Dasyncplus.deep=auto` (log2(cores) + 4), `-Dasyncplus.spins` and `-Dasyncplus.yields` (idle
   back-off, here 50 and 20 instead of 200 and 60), and `-Dasyncplus.minSplit` (do not split a loop
   range below 16 iterations).


### 50,000 agents

| step | engine | runs | mean ms | p99 ms | missed 16 ms (of 600) | busy cores |
|---|---|---|---|---|---|---|
| baseline (as in the first report) | asyncplus | 3 | 39.3 | 53.1 | 600 | 3.88 |
| baseline (as in the first report) | expert-jobsystem | 3 | 43.1 | 60.2 | 600 | 3.55 |
| + data sorted by map area | asyncplus | 3 | 39.3 | 55.9 | 600 | 3.69 |
| + data sorted by map area | expert-jobsystem | 3 | 41.8 | 58.9 | 600 | 3.47 |
| + no per-agent allocation | asyncplus | 3 | 38.9 | 55.0 | 600 | 3.71 |
| + no per-agent allocation | expert-jobsystem | 3 | 42.6 | 60.7 | 600 | 3.47 |
| + Vector API kernels | asyncplus | 3 | 27.9 | 35.8 | 600 | 3.63 |
| + Vector API kernels | expert-jobsystem | 3 | 30.9 | 41.4 | 600 | 3.38 |
| + fused frame (no barriers between systems) | asyncplus-fused | 3 | 27.4 | 35.1 | 600 | 3.67 |
| + fused frame (no barriers between systems) | expert-fused | 3 | 27.8 | 38.4 | 600 | 3.57 |
| + scheduler settings (deep=auto, shorter idle spin, min split 16) | asyncplus | 3 | 26.8 | 35.6 | 600 | 3.62 |
| + scheduler settings (deep=auto, shorter idle spin, min split 16) | asyncplus-fused | 3 | 26.5 | 38.0 | 600 | 3.63 |

### 20,000 agents

| step | engine | runs | mean ms | p99 ms | missed 16 ms (of 600) | busy cores |
|---|---|---|---|---|---|---|
| baseline (as in the first report) | asyncplus | 3 | 14.9 | 19.4 | 104 | 3.87 |
| baseline (as in the first report) | expert-jobsystem | 3 | 17.5 | 24.5 | 342 | 3.36 |
| + data sorted by map area | asyncplus | 3 | 15.4 | 23.3 | 146 | 3.78 |
| + data sorted by map area | expert-jobsystem | 3 | 17.2 | 24.4 | 326 | 3.29 |
| + no per-agent allocation | asyncplus | 3 | 14.6 | 19.3 | 70 | 3.81 |
| + no per-agent allocation | expert-jobsystem | 3 | 17.1 | 25.0 | 317 | 3.30 |
| + Vector API kernels | asyncplus | 3 | 10.3 | 15.6 | 5 | 3.74 |
| + Vector API kernels | expert-jobsystem | 3 | 12.1 | 16.8 | 8 | 3.21 |
| + fused frame (no barriers between systems) | asyncplus-fused | 3 | 10.2 | 14.1 | 2 | 3.74 |
| + fused frame (no barriers between systems) | expert-fused | 3 | 11.1 | 15.8 | 4 | 3.45 |
| + scheduler settings (deep=auto, shorter idle spin, min split 16) | asyncplus | 3 | 10.2 | 15.4 | 3 | 3.72 |
| + scheduler settings (deep=auto, shorter idle spin, min split 16) | asyncplus-fused | 3 | 10.1 | 14.5 | 1 | 3.73 |

**Findings (4 cores).**
- **The Vector API was by far the biggest gain, about 28% for both engines** (AsyncPlus 38.9 to
  27.9 ms, expert 42.6 to 30.9 ms at 50,000 agents). It is not an AsyncPlus advantage: it speeds up
  the shared game code.
- **Sorting by map area and removing allocations gave 0–3%**, within the noise. Re-sorting costs a
  sequential pass of about 1–2 ms per frame, which cancels most of the cache gain at this size.
- **Fusing the frame helped the expert job system (10%) much more than AsyncPlus (2%).** AsyncPlus
  already lost little time at the barriers between systems; the job-handle chain did.
- **The scheduler settings gave 1–3% at 4 cores.** They target the 32-core issues (idle CPU, p99),
  so they need a 32-core run to judge.
- **Net result: AsyncPlus is ahead of the expert job system, but by a little.** Best against best
  (both fused, both with changes 2–4), AsyncPlus was 5% faster at 50,000 agents (26.5 vs 27.8 ms)
  and 9% faster at 20,000 agents (10.1 vs 11.1 ms, 1 vs 4 missed frames of 600). Against the
  expert's original job-handle design with the same data changes it is 14–17% faster. A 5% gap is
  within the noise of these runs.

## Round 3: frame deadline and priority (4 cores, local)

New in `asyncplus-core`: `Par.withDeadline(deadlineNanos, body)` and `Par.expired()`. A timer
thread flips one flag at the deadline, so every task of the run, wherever it was stolen to, can
check it with one volatile read instead of reading the clock. In the game, distant agents' AI is
skipped once the flag is set, and the agent reuses last frame's decision. Near-first ordering
(`-Dpriority=true`) runs agents close to the camera first, so only distant AI is ever dropped.
Frames without a budget stay bit-identical (`priorityOrderGivesTheSameFrames`).

All configurations below have the round-2 changes and a fused frame (`scripts/run_game_deadline.sh`,
3 runs each). In the 30,000-agent scene, distant AI is dropped after 8 ms; in the 50,000-agent
scene, after 10 ms.

| scene | configuration | engine | mean ms | p99 ms | missed 16 ms (of 600), runs | distant AI dropped |
|---|---|---|---|---|---|---|
| 30k | index order, clock check | expert-fused | 14.8 | 20.9 | 118, 83, 145 | 43% |
| 30k | index order, clock check | asyncplus-fused | 14.0 | 19.5 | 105, 46, 43 | 44% |
| 30k | near first, clock check | expert-fused | 14.7 | 21.0 | 120, 102, 84 | 58% |
| 30k | near first, clock check | asyncplus-fused | 14.2 | 19.7 | 77, 75, 72 | 55% |
| 30k | near first, `Par.withDeadline` | asyncplus-fused | 14.4 | 20.1 | 86, 84, 99 | 44% |
| 50k | index order, clock check | expert-fused | 23.3 | 31.0 | 600 | 54% |
| 50k | index order, clock check | asyncplus-fused | 23.3 | 31.1 | 598–600 | 57% |
| 50k | near first, clock check | expert-fused | 22.8 | 31.2 | 596–597 | 72% |
| 50k | near first, clock check | asyncplus-fused | 22.7 | 29.9 | 595–598 | 74% |
| 50k | near first, `Par.withDeadline` | asyncplus-fused | 23.2 | 31.4 | 597–600 | 67% |

**Findings.**
- **The deadline and priority did not make frames faster.** Dropping distant AI only shortens
  the AI part of the frame; pathfinding, physics and animation still run for every agent. At
  50,000 agents on 4 cores no configuration came near 16 ms.
- **Near-first ordering protects nearby agents but drops more distant AI** (55–74% instead of
  43–57%), because distant agents now always come last, after the deadline.
- **`Par.withDeadline` dropped 10–20% less distant AI than the clock check under near-first
  ordering**, at about the same frame time. That is a quality gain, not a speed gain.
- **The clearest AsyncPlus edge in this scene is still the plain fused loop.** In the 30,000-agent
  scene it missed fewer frames than the hand-written expert version in every run (median 46 vs
  118 of 600), with mean frame time 14.0 vs 14.8 ms.
- `Par.withDeadline` is a library primitive the expert job system does not have. It is most useful
  where the dropped work is a large share of the frame, which is not the case here.

## Round 2 speed changes on 16 and 32 cores (AWS c7a.8xlarge)

Same steps as the 4-core Round 2 table (`scripts/run_game_opt.sh`), with 400 measured frames and 3 runs
per row. Cells show the median of 3 runs: mean ms / p99 ms / busy cores. Each step adds to the one above
it. "fused" means asyncplus-fused versus expert-fused. "+scheduler" is AsyncPlus only
(`deep=auto, spins=50, yields=20, minSplit=16`), shown for plain and fused AsyncPlus. At 50k agents,
no row missed a 16 ms frame, except one miss for the expert job system with Vector kernels on 16 cores.
At 400k agents, every frame was missed in every row.

| step | 16c 50k AsyncPlus | 16c 50k expert | 32c 50k AsyncPlus | 32c 50k expert |
|---|---|---|---|---|
| baseline | 8.3 / 11.1 / 14.5 | 9.0 / 12.1 / 12.7 | 5.3 / 8.6 / 26.1 | 5.2 / 6.9 / 23.6 |
| + sorted by map area | 9.1 / 11.9 / 12.5 | 9.7 / 12.7 / 10.8 | 6.9 / 9.6 / 19.9 | 6.8 / 8.2 / 16.3 |
| + no per-agent allocation | 9.4 / 11.9 / 12.5 | 9.7 / 12.7 / 10.9 | 7.0 / 8.7 / 20.2 | 7.0 / 8.6 / 16.8 |
| + Vector API kernels | 7.4 / 8.8 / 11.7 | 7.8 / 9.3 / 10.1 | 6.6 / 7.7 / 20.3 | 5.9 / 7.3 / 15.9 |
| + fused frame | 6.8 / 8.0 / 11.9 | 7.0 / 8.6 / 10.9 | 4.9 / 5.7 / 18.9 | 5.1 / 5.8 / 15.9 |
| + scheduler (plain) | 8.3 / 9.7 / 11.8 | | 5.7 / 6.5 / 17.8 | |
| + scheduler (fused) | 6.7 / 8.0 / 11.8 | | 4.8 / 5.6 / 17.5 | |

| step | 16c 400k AsyncPlus | 16c 400k expert | 32c 400k AsyncPlus | 32c 400k expert |
|---|---|---|---|---|
| baseline | 65.6 / 79.6 / 15.0 | 72.9 / 87.8 / 13.5 | 38.2 / 47.7 / 28.2 | 39.8 / 48.4 / 25.9 |
| + sorted by map area | 62.0 / 73.0 / 13.3 | 67.3 / 79.3 / 11.9 | 41.9 / 50.0 / 22.2 | 43.6 / 51.2 / 19.3 |
| + no per-agent allocation | 64.1 / 76.4 / 13.4 | 68.0 / 79.5 / 12.1 | 42.8 / 51.0 / 22.5 | 44.7 / 52.3 / 19.5 |
| + Vector API kernels | 48.7 / 56.9 / 12.5 | 51.8 / 58.2 / 11.2 | 36.5 / 42.4 / 20.9 | 35.9 / 40.8 / 18.1 |
| + fused frame | 47.4 / 54.4 / 12.9 | 50.5 / 58.1 / 11.9 | 32.1 / 38.4 / 20.9 | 33.3 / 38.1 / 18.4 |
| + scheduler (plain) | 49.0 / 57.3 / 12.3 | | 35.0 / 41.3 / 19.2 | |
| + scheduler (fused) | 45.9 / 52.9 / 12.6 | | 32.4 / 38.1 / 20.0 | |

**Findings.**
- **Best against best, AsyncPlus is ahead by 3–9% in all four cells.** The mean frame times are:
  - 16c/50k: 6.7 vs 7.0 ms.
  - 32c/50k: 4.8 vs 5.1 ms.
  - 16c/400k: 45.9 vs 50.5 ms.
  - 32c/400k: 32.1 vs 33.3 ms.

  p99 is about equal at 32 cores (5.6 vs 5.8 ms; 38.1 vs 38.1 ms). This is a small lead, not a
  decisive one.
- **The Vector API is the only large gain**, as on 4 cores: 18–26% at 16 cores and 4–13% at 32 cores.
- **Sorting by map area hurts at 32 cores.** The reordering pass is sequential and costs about
  1.5 ms per frame (50k: 5.3 → 6.9 ms). At 16 cores with 400k agents it helps slightly (65.6 → 62.0 ms).
- **The fused frame helps both engines most at 32 cores** (50k: AsyncPlus 6.6 → 4.9 ms, expert 5.9 → 5.1 ms).
- **The scheduler settings mainly save CPU.** For plain AsyncPlus at 32 cores and 50k agents:
  - Busy cores fell from 20.3 to 17.8.
  - p99 improved from 7.7 to 6.5 ms.
  - Mean frame time improved from 6.6 to 5.7 ms.

  For the fused frame, the change is within noise.
- **AsyncPlus keeps more cores busy than the expert job system** (about 2–4 more at 32 cores), so
  part of its lead is bought with extra CPU.
- **At 32 cores the sequential bookkeeping now dominates** (grid rebuild and reordering), so the
  next gain should come from making that work parallel.

## Round 4: parallel grid rebuild (4 cores, local)

At 32 cores the per-frame bookkeeping is the bottleneck: the grid rebuild and the sort by map area
both run on one thread. With `-DparGrid=true`, each engine runs this bookkeeping on its own workers.
The expert job system uses a ForkJoin parallel-for, and AsyncPlus uses a `Par.sumLong` loop.

The parallel version is a stable counting sort in three steps:
1. Each id range counts its agents per band of grid rows.
2. Each id range scatters its agents into its own slice of each band.
3. Each band sorts its agents into cells. In the same task, it moves the agents' data into their new
   slots, so the sort by map area needs no separate step.

Frames stay bit-identical. A new test, `parallelGridRebuildGivesTheSameFrames`, checks every engine,
with sorting on and off. All 5 tests pass.

Local results on a shared 4-vCPU container are noisy, and they are not encouraging:

- **50k agents, full frames, fused, sorted, Vector API, 3 runs each:**
  - Expert: 19.1–19.7 ms → 20.4–21.0 ms.
  - AsyncPlus: 20.4–21.0 ms → 19.6–21.9 ms.
  - The rebuild is worth at most about 0.7 ms per frame here. Waking the workers three times costs about as much as it saves.
- **400k agents, full frames, sorted, 1 run before the time limit:**
  - Expert: 139.8 → 125.6 ms.
  - AsyncPlus (first version, recursive `Par.bothLong`): 130.7 → 143.9 ms.
- **The rebuild alone at 400k (best of 60, 3 repeats):**
  - One thread: 6.7–9.0 ms.
  - Expert: 5.5–7.2 ms.
  - AsyncPlus with `Par.sumLong`: 7.8–9.5 ms.
  - AsyncPlus with recursive `Par.bothLong`: 10.1–13.0 ms.

  So AsyncPlus is now the slower of the two on this coarse, memory-bound work. A diagnostic run of
  256 equal chunks often kept only 2–3 of the 4 AsyncPlus workers busy, but all 4 ForkJoin workers.
  Lazy task creation spreads a few large chunks more slowly than eager splitting does.

The step it is meant for, 32 cores, needs an AWS run. It is in `scripts/run_game_opt.sh` as step 6
(`6-par-grid`).
