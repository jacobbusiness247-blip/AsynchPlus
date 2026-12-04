package io.asyncplus.game;

/** Runs the four systems of one frame over every agent, in order: AI, pathfinding, physics, animation. */
public interface Engine extends AutoCloseable {
    String name();

    void runSystems(World w);

    @Override
    default void close() {
    }
}
