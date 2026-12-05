package io.asyncplus.game;

/** Reference: one thread, the plain loops. */
public final class SequentialEngine implements Engine {
    @Override
    public String name() {
        return "sequential";
    }

    @Override
    public void runSystems(World w) {
        Systems.aiPass(w);
        Systems.pathPass(w);
        Systems.physicsPass(w);
        Systems.animationPass(w);
    }
}
