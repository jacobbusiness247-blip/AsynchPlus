package io.asyncplus.game;

import jdk.incubator.vector.FloatVector;
import jdk.incubator.vector.VectorMask;
import jdk.incubator.vector.VectorOperators;
import jdk.incubator.vector.VectorSpecies;

/**
 * The two neighbour loops with the Java Vector API. They need the agent data sorted by cell
 * ({@link World#sorted}), so a cell's agents are a contiguous range of the position arrays. The
 * per-lane sums are added up in a different order from the scalar loops, so results differ from
 * the scalar version in the last bits; every engine uses the same code, so engines still agree.
 */
final class Simd {
    static final VectorSpecies<Float> F = FloatVector.SPECIES_PREFERRED;

    private Simd() {
    }

    /** Neighbours within R: count, sums of position and velocity, and the K nearest (into sc). */
    static void scanNearest(World w, int i, Scratch sc) {
        float x = w.px[i], y = w.py[i];
        float r2 = World.R * World.R;
        int gw = w.gridW;
        int gx = Math.min(gw - 1, (int) (x / World.R)), gy = Math.min(gw - 1, (int) (y / World.R));
        FloatVector sx = FloatVector.zero(F), sy = FloatVector.zero(F), svx = FloatVector.zero(F), svy = FloatVector.zero(F);
        int crowd = 0, found = 0;
        int[] nb = sc.nb;
        float[] nd = sc.nd, lanes = sc.lanes;
        int K = Systems.K;
        float[] px = w.px, py = w.py, vx = w.vx, vy = w.vy;
        for (int yy = Math.max(0, gy - 1); yy <= Math.min(gw - 1, gy + 1); yy++) {
            int c0 = yy * gw + Math.max(0, gx - 1), c1 = yy * gw + Math.min(gw - 1, gx + 1);
            // sorted: the 3 cells of this row are one contiguous range
            int from = w.cellStart[c0], to = w.cellStart[c1 + 1];
            for (int k = from; k < to; k += F.length()) {
                VectorMask<Float> in = F.indexInRange(k, to);
                FloatVector ax = FloatVector.fromArray(F, px, k, in);
                FloatVector ay = FloatVector.fromArray(F, py, k, in);
                FloatVector dx = ax.sub(x), dy = ay.sub(y);
                FloatVector d2 = dx.mul(dx).add(dy.mul(dy));
                VectorMask<Float> m = in.and(d2.compare(VectorOperators.LE, r2));
                if (i >= k && i < k + F.length()) {
                    m = m.andNot(VectorMask.fromLong(F, 1L << (i - k))); // drop the agent itself
                }
                if (!m.anyTrue()) {
                    continue;
                }
                crowd += m.trueCount();
                sx = sx.add(ax, m);
                sy = sy.add(ay, m);
                svx = svx.add(FloatVector.fromArray(F, vx, k, in), m);
                svy = svy.add(FloatVector.fromArray(F, vy, k, in), m);
                d2.intoArray(lanes, 0);
                long bits = m.toLong();
                while (bits != 0) {
                    int lane = Long.numberOfTrailingZeros(bits);
                    bits &= bits - 1;
                    float v = lanes[lane];
                    int j = k + lane;
                    int p = Math.min(found, K - 1);
                    if (found < K || v < nd[K - 1]) {
                        while (p > 0 && nd[p - 1] > v) {
                            nd[p] = nd[p - 1];
                            nb[p] = nb[p - 1];
                            p--;
                        }
                        nd[p] = v;
                        nb[p] = j;
                        if (found < K) {
                            found++;
                        }
                    }
                }
            }
        }
        sc.found = found;
        sc.crowd = crowd;
        sc.sumX = sx.reduceLanes(VectorOperators.ADD);
        sc.sumY = sy.reduceLanes(VectorOperators.ADD);
        sc.sumVx = svx.reduceLanes(VectorOperators.ADD);
        sc.sumVy = svy.reduceLanes(VectorOperators.ADD);
    }

    /** Separation push from neighbours closer than R/2, packed as two float bits in a long. */
    static long separation(World w, int i) {
        float x = w.px[i], y = w.py[i];
        float r2 = (World.R / 2) * (World.R / 2);
        int gw = w.gridW;
        int gx = Math.min(gw - 1, (int) (x / World.R)), gy = Math.min(gw - 1, (int) (y / World.R));
        FloatVector ax = FloatVector.zero(F), ay = FloatVector.zero(F);
        float[] px = w.px, py = w.py;
        for (int yy = Math.max(0, gy - 1); yy <= Math.min(gw - 1, gy + 1); yy++) {
            int c0 = yy * gw + Math.max(0, gx - 1), c1 = yy * gw + Math.min(gw - 1, gx + 1);
            int from = w.cellStart[c0], to = w.cellStart[c1 + 1];
            for (int k = from; k < to; k += F.length()) {
                VectorMask<Float> in = F.indexInRange(k, to);
                FloatVector dx = FloatVector.broadcast(F, x).sub(FloatVector.fromArray(F, px, k, in));
                FloatVector dy = FloatVector.broadcast(F, y).sub(FloatVector.fromArray(F, py, k, in));
                FloatVector d2 = dx.mul(dx).add(dy.mul(dy));
                // the agent itself has d2 == 0 and is excluded by d2 > 1e-6
                VectorMask<Float> m = in.and(d2.compare(VectorOperators.LT, r2)).and(d2.compare(VectorOperators.GT, 1e-6f));
                if (!m.anyTrue()) {
                    continue;
                }
                FloatVector f = FloatVector.broadcast(F, 1f).div(d2.lanewise(VectorOperators.SQRT)).mul(FloatVector.broadcast(F, r2).sub(d2));
                ax = ax.add(dx.mul(f), m);
                ay = ay.add(dy.mul(f), m);
            }
        }
        float sx = ax.reduceLanes(VectorOperators.ADD), sy = ay.reduceLanes(VectorOperators.ADD);
        return ((long) Float.floatToRawIntBits(sx) << 32) | (Float.floatToRawIntBits(sy) & 0xFFFFFFFFL);
    }
}
