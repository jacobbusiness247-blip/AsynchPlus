package io.asyncplus.game;

/** Per-thread buffers for the AI's neighbour search, so the hot loop allocates nothing. */
final class Scratch {
    private static final ThreadLocal<Scratch> LOCAL = ThreadLocal.withInitial(Scratch::new);

    final int[] nb = new int[Systems.K];
    final float[] nd = new float[Systems.K];
    final float[] ox = new float[Systems.K], oy = new float[Systems.K], inv = new float[Systems.K];
    final float[] lanes = new float[64];
    // results of Simd.scanNearest
    int found, crowd;
    float sumX, sumY, sumVx, sumVy;

    static Scratch get() {
        return LOCAL.get();
    }
}
