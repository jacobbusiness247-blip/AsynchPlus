package io.asyncplus.game;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** Every engine must compute exactly the same frames as the sequential reference. */
class EnginesAgreeTest {
    static final String[] ENGINES = {"typical", "expert", "expert-fused", "artemis", "artemis-asyncplus",
        "asyncplus", "asyncplus-fused"};

    static long run(String engine, int frames, boolean sorted, boolean noAlloc, boolean simd) {
        World w = new World(6_000, 3, 0.7, 7);
        w.sorted = sorted;
        w.noAlloc = noAlloc;
        w.simd = simd;
        try (Engine e = FrameBench.engine(engine, w, 4)) {
            for (int f = 0; f < frames; f++) {
                FrameBench.frame(w, e, 0);
            }
        }
        return w.checksum();
    }

    @Test
    void allEnginesMatchSequential() {
        long ref = run("sequential", 40, false, false, false);
        for (String e : ENGINES) {
            assertEquals(ref, run(e, 40, false, false, false), e);
        }
    }

    /** Sorting the data by map area and reusing scratch buffers must not change a single bit. */
    @Test
    void sortedAndAllocationFreeGiveTheSameFrames() {
        long ref = run("sequential", 40, false, false, false);
        assertEquals(ref, run("sequential", 40, true, true, false));
        for (String e : ENGINES) {
            assertEquals(ref, run(e, 40, true, true, false), e);
        }
    }

    /** Processing near agents first (no budget) must not change the frames either. */
    @Test
    void priorityOrderGivesTheSameFrames() {
        long ref = run("sequential", 40, true, true, false);
        for (String e : new String[] {"expert-fused", "asyncplus-fused"}) {
            World w = new World(6_000, 3, 0.7, 7);
            w.sorted = true;
            w.noAlloc = true;
            w.prioritized = true;
            try (Engine en = FrameBench.engine(e, w, 4)) {
                for (int f = 0; f < 40; f++) {
                    FrameBench.frame(w, en, 0);
                }
            }
            assertEquals(ref, w.checksum(), e);
        }
    }

    /** The vector kernels sum in another order, so they are compared with the sequential vector run. */
    @Test
    void vectorKernelsAgreeAcrossEngines() {
        long ref = run("sequential", 40, true, true, true);
        for (String e : ENGINES) {
            assertEquals(ref, run(e, 40, true, true, true), e);
        }
    }

    /** Rebuilding the grid and sorting in parallel must give exactly the same frames. */
    @Test
    void parallelGridRebuildGivesTheSameFrames() {
        for (boolean sorted : new boolean[] {false, true}) {
            long ref = run("sequential", 40, sorted, true, sorted);
            for (String e : ENGINES) {
                World w = new World(6_000, 3, 0.7, 7);
                w.sorted = sorted;
                w.noAlloc = true;
                w.simd = sorted;
                w.parGrid = true;
                try (Engine en = FrameBench.engine(e, w, 4)) {
                    for (int f = 0; f < 40; f++) {
                        FrameBench.frame(w, en, 0);
                    }
                }
                assertEquals(ref, w.checksum(), e + " sorted=" + sorted);
            }
        }
    }
}
