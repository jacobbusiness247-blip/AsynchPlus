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
