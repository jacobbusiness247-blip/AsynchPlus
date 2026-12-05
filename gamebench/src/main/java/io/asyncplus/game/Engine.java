package io.asyncplus.game;

/** Runs the four systems of one frame over every agent, in order: AI, pathfinding, physics, animation. */
public interface Engine extends AutoCloseable {
    String name();

    void runSystems(World w);

    /** True if the engine already ran each agent's end-of-frame goal check inside its update. */
    default boolean retargetsInline() {
        return false;
    }

    @Override
    default void close() {
    }
}
