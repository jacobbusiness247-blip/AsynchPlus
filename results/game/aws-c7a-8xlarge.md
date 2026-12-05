# Game benchmark on AWS c7a.8xlarge (32 vCPUs, AMD EPYC 4th gen), 2026-12-05

Medians over repeats (3 runs for 50,000 agents with 600 measured frames; 2 runs for 400,000 agents
with 300 measured frames), produced by `scripts/game_summary.py` on the machine's CSVs. The raw
CSVs are in `cloud-results.tgz` in the run's S3 bucket; these tables were transcribed from the
summary output. Artemis-odb as shipped was not run on the 400,000-agent scene (single-threaded,
too slow).

### 50,000 agents, budget off

| cores | engine | mean ms | p99 ms | missed 16 ms frames (of 600) | busy cores |
|---|---|---|---|---|---|
| 8 | typical-fixed-regions | 50.2 | 82.9 | 600 | 2.27 |
| 8 | expert-jobsystem | 17.2 | 22.9 | 315 | 6.75 |
| 8 | artemis | 113.0 | 143.7 | 600 | 1.00 |
| 8 | artemis-asyncplus | 15.5 | 19.9 | 255 | 7.78 |
| 8 | asyncplus | 15.2 | 20.0 | 241 | 7.79 |
| 16 | typical-fixed-regions | 34.0 | 56.1 | 600 | 3.40 |
| 16 | expert-jobsystem | 9.6 | 12.6 | 1 | 12.66 |
| 16 | artemis | 113.5 | 144.4 | 600 | 1.00 |
| 16 | artemis-asyncplus | 8.9 | 12.4 | 1 | 14.64 |
| 16 | asyncplus | 8.7 | 12.2 | 1 | 14.65 |
| 32 | typical-fixed-regions | 21.7 | 35.0 | 278 | 5.36 |
| 32 | expert-jobsystem | 5.5 | 7.2 | 1 | 23.91 |
| 32 | artemis | 113.5 | 144.2 | 600 | 1.00 |
| 32 | artemis-asyncplus | 5.7 | 9.4 | 1 | 26.66 |
| 32 | asyncplus | 5.5 | 8.9 | 1 | 26.46 |

### 50,000 agents, low-priority AI shed after 10 ms

| cores | engine | mean ms | p99 ms | missed (of 600) | busy cores | low-priority AI shed |
|---|---|---|---|---|---|---|
| 8 | typical-fixed-regions | 37.1 | 52.9 | 600 | 2.64 | 34% |
| 8 | expert-jobsystem | 16.9 | 22.0 | 307 | 6.66 | 7% |
| 8 | artemis | 88.7 | 109.0 | 600 | 1.00 | 93% |
| 8 | artemis-asyncplus | 15.6 | 19.9 | 240 | 7.65 | 4% |
| 8 | asyncplus | 15.3 | 19.2 | 216 | 7.65 | 4% |
| 16 | typical-fixed-regions | 33.0 | 53.6 | 600 | 3.35 | 16% |
| 16 | expert-jobsystem | 9.4 | 12.3 | 0 | 12.28 | 0% |
| 16 | artemis | 88.6 | 108.8 | 600 | 1.00 | 93% |
| 16 | artemis-asyncplus | 9.0 | 11.9 | 0 | 14.06 | 0% |
| 16 | asyncplus | 9.1 | 12.7 | 1 | 13.96 | 0% |
| 32 | typical-fixed-regions | 22.2 | 35.5 | 280 | 5.37 | 3% |
| 32 | expert-jobsystem | 5.6 | 7.2 | 1 | 23.23 | 0% |
| 32 | artemis | 88.9 | 109.2 | 600 | 1.00 | 93% |
| 32 | artemis-asyncplus | 5.8 | 9.5 | 1 | 25.11 | 0% |
| 32 | asyncplus | 5.6 | 9.5 | 0 | 25.87 | 0% |

### 400,000 agents, budget off (every frame misses 16 ms on this machine)

| cores | engine | mean ms | p99 ms | busy cores |
|---|---|---|---|---|
| 8 | typical-fixed-regions | 312.6 | 356.0 | 2.46 |
| 8 | expert-jobsystem | 105.5 | 121.1 | 7.30 |
| 8 | artemis-asyncplus | 103.1 | 118.8 | 7.79 |
| 8 | asyncplus | 99.4 | 114.7 | 7.79 |
| 16 | typical-fixed-regions | 222.5 | 274.4 | 3.49 |
| 16 | expert-jobsystem | 58.6 | 69.0 | 13.29 |
| 16 | artemis-asyncplus | 55.0 | 63.6 | 14.82 |
| 16 | asyncplus | 53.3 | 61.3 | 14.86 |
| 32 | typical-fixed-regions | 124.2 | 168.4 | 6.32 |
| 32 | expert-jobsystem | 32.6 | 39.1 | 25.35 |
| 32 | artemis-asyncplus | 32.1 | 38.4 | 27.62 |
| 32 | asyncplus | 31.0 | 38.6 | 27.73 |

### 400,000 agents, low-priority AI shed after 10 ms

| cores | engine | mean ms | p99 ms | busy cores | low-priority AI shed |
|---|---|---|---|---|---|
| 8 | typical-fixed-regions | 197.2 | 301.1 | 2.63 | 75% |
| 8 | expert-jobsystem | 80.6 | 105.4 | 7.03 | 85% |
| 8 | artemis-asyncplus | 74.3 | 98.0 | 7.55 | 70% |
| 8 | asyncplus | 74.1 | 97.7 | 7.58 | 69% |
| 16 | typical-fixed-regions | 145.6 | 211.0 | 3.67 | 70% |
| 16 | expert-jobsystem | 47.4 | 61.8 | 12.50 | 74% |
| 16 | artemis-asyncplus | 43.9 | 57.0 | 14.02 | 56% |
| 16 | asyncplus | 42.6 | 56.7 | 13.97 | 56% |
| 32 | typical-fixed-regions | 93.6 | 140.1 | 6.04 | 64% |
| 32 | expert-jobsystem | 28.4 | 36.0 | 23.27 | 52% |
| 32 | artemis-asyncplus | 27.9 | 36.3 | 25.43 | 44% |
| 32 | asyncplus | 27.4 | 35.9 | 25.30 | 42% |
