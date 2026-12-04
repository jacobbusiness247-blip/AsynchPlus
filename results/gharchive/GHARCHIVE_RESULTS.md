# JSON tree fingerprint on real data: GH Archive, 2026-12-02 (all 24 hours)

The machine was AWS c7a.8xlarge (32 cores, us-east-2) with OpenJDK 21.0.13. The data was the 101,412
public GitHub events for the whole day. They were grouped two ways, each in the order its groups were
first seen: by repository (`repo.name`) and by account (`actor.login`). The same document was used
at every core count. Each time is the median of 5 timed runs after 2 warm-ups. Every run's fingerprint
matched the sequential one.

## How skewed the real data is

| Grouping | Groups | Largest group | Top 10 groups | Top 1% of groups | Groups with 1 event |
|---|---|---|---|---|---|
| By repository | 63,147 | 282 events (0.3%) | 1.6% | 13.7% | 78.6% |
| By account | 51,887 | 9,315 events (9.2%), `github-actions[bot]` | 18.5% | 30.2% | 80.0% |

The busiest repositories that day were lefttosolve2/open-math-agents (282 events), a scale-test
repository (280) and open-goat/pequalnp-proofs (227). The busiest accounts were all bots or tools:
github-actions[bot] (9,315), dependabot[bot] (3,475), coderabbitai[bot] (1,732), Copilot (1,016) and
chatgpt-codex-connector[bot] (826).

Grouped by repository, the data is a long flat tail. Grouped by account, it has one dominant head,
like the generated test document, where one customer holds 40% of the orders.

## Times (ms, lower is better)

| Grouping | Style | 1 core | 4 | 16 | 32 | Speedup at 32 cores vs typical |
|---|---|---|---|---|---|---|
| By repository | Typical recursive | 1355.4 | 1060.3 | 1089.6 | 1079.1 | 1.0x |
| By repository | Expert: parallel stream over the top level | 1361.3 | 400.2 | 124.4 | 68.6 | 15.7x |
| By repository | **AsyncPlus compiled (`@Parallel`)** | 1391.3 | 311.3 | 75.6 | **44.9** | **24.0x** |
| By account | Typical recursive | 1388.5 | 1056.4 | 1123.4 | 1072.1 | 1.0x |
| By account | Expert: parallel stream over the top level | 1390.5 | 641.5 | 418.2 | 325.5 | 3.3x |
| By account | **AsyncPlus compiled (`@Parallel`)** | 1412.5 | 314.3 | 75.6 | **39.1** | **27.4x** |

AsyncPlus keeps all cores busy: it averaged 31.8 of 32 busy threads, against 2.9 for the expert
version on the account grouping.

## What it shows

- **The result holds on real data.** At 32 cores, the plain recursive code compiled with `@Parallel`
  is 24 to 27 times faster than the typical code.
- **On the bot-heavy account grouping, the expert approach stalls.** Its top-level parallel stream
  reaches 3.3x, because the thread that gets github-actions[bot] (9% of all events) works alone.
  AsyncPlus also splits inside that group and is 8.3x faster than the expert version.
- **On the flat repository grouping, AsyncPlus still wins.** The top level has 63,000 small groups,
  which is the expert approach's best case, yet AsyncPlus is 1.5x faster at 32 cores. It splits
  the big groups' event arrays and objects as well.
- **The cost on one core is small:** AsyncPlus is 2 to 3% slower than the sequential code (1391 vs 1355 ms).

Caveat: GH Archive recorded only about 4,200 events an hour on this day. That is far fewer than
older archives. Its coverage now looks like a sample of GitHub activity rather than all of it. This
is an inference from the file sizes, which were 4 to 8 MB of gzip per hour. The skew pattern (bots
dominate accounts) matches what GitHub data is known for.

Scripts: `scripts/run_gharchive.sh` (runs locally on any machine) and
`scripts/aws_launch_gharchive.sh` (one paste in CloudShell, capped at 32 cores and 2 hours).
