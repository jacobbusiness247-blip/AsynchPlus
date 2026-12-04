package io.asyncplus.game;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** Every engine must compute exactly the same frames as the sequential reference. */
class EnginesAgreeTest {
    static long run(String engine, int frames) {
        World w = new World(6_000, 3, 0.7, 7);
        try (Engine e = FrameBench.engine(engine, w, 4)) {
            for (int f = 0; f < frames; f++) {
                FrameBench.frame(w, e, 0);
            }
        }
        return w.checksum();
    }

    @Test
    void allEnginesMatchSequential() {
        long ref = run("sequential", 40);
        for (String e : new String[] {"typical", "expert", "artemis", "artemis-asyncplus", "asyncplus"}) {
            assertEquals(ref, run(e, 40), e);
        }
    }
}
