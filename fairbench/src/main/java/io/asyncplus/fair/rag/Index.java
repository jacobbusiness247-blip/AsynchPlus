package io.asyncplus.fair.rag;

import java.util.Arrays;
import java.util.SplittableRandom;

/**
 * An in-memory vector index split into shards. Searching a shard is CPU-bound: a dot
 * product against every vector, keeping the top k.
 */
public final class Index {
    public final int shards;
    public final int perShard;
    public final int dims;
    final float[][] data; // data[shard] = perShard * dims floats

    public Index(int shards, int perShard, int dims, long seed) {
        this.shards = shards;
        this.perShard = perShard;
        this.dims = dims;
        this.data = new float[shards][];
        for (int s = 0; s < shards; s++) {
            SplittableRandom r = new SplittableRandom(seed + s);
            float[] d = new float[perShard * dims];
            for (int i = 0; i < d.length; i++) {
                d[i] = (float) (r.nextDouble() * 2 - 1);
            }
            data[s] = d;
        }
    }

    public static Index standard() {
        return new Index(16, 20_000, 128, 11L);
    }

    /** Deterministic query embedding for query id {@code q}. */
    public float[] embed(int q) {
        SplittableRandom r = new SplittableRandom(1_000_000L + q);
        float[] v = new float[dims];
        for (int i = 0; i < dims; i++) {
            v[i] = (float) (r.nextDouble() * 2 - 1);
        }
        return v;
    }

    /** A scored hit: global document id and score. Ordered best first, ties by id. */
    public record Hit(int doc, float score) implements Comparable<Hit> {
        @Override
        public int compareTo(Hit o) {
            int c = Float.compare(o.score, score);
            return c != 0 ? c : Integer.compare(doc, o.doc);
        }
    }

    /** Top {@code k} hits in shard {@code s}. */
    public Hit[] searchShard(int s, float[] q, int k) {
        float[] d = data[s];
        float[] bestScore = new float[k];
        int[] bestDoc = new int[k];
        Arrays.fill(bestScore, Float.NEGATIVE_INFINITY);
        Arrays.fill(bestDoc, Integer.MAX_VALUE);
        for (int i = 0; i < perShard; i++) {
            float dot = 0;
            int off = i * dims;
            for (int j = 0; j < dims; j++) {
                dot += d[off + j] * q[j];
            }
            int doc = s * perShard + i;
            if (dot > bestScore[k - 1]) {
                int pos = k - 1;
                while (pos > 0 && dot > bestScore[pos - 1]) {
                    bestScore[pos] = bestScore[pos - 1];
                    bestDoc[pos] = bestDoc[pos - 1];
                    pos--;
                }
                bestScore[pos] = dot;
                bestDoc[pos] = doc;
            }
        }
        Hit[] hits = new Hit[k];
        for (int i = 0; i < k; i++) {
            hits[i] = new Hit(bestDoc[i], bestScore[i]);
        }
        return hits;
    }

    /** Merges per-shard results into the global top k. */
    public static Hit[] merge(java.util.List<Hit[]> perShard, int k) {
        return perShard.stream().flatMap(Arrays::stream).sorted().limit(k).toArray(Hit[]::new);
    }
}
