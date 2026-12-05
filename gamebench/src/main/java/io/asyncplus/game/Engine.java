package io.asyncplus.game;

/** Runs the four systems of one frame over every agent, in order: AI, pathfinding, physics, animation. */
public interface Engine extends AutoCloseable {
    String name();

    void runSystems(World w);

    /** True if the engine already ran each agent's end-of-frame goal check inside its update. */
    default boolean retargetsInline() {
        return false;
    }

    /** Runs independent chunks of frame bookkeeping (the grid rebuild) on this engine's workers. */
    default void parallelChunks(int count, java.util.function.IntConsumer body) {
        World.SEQUENTIAL.run(count, body);
    }

    @Override
    default void close() {
    }
}
