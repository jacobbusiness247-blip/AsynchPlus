package io.asyncplus.projects.p3hedge;

import io.asyncplus.projects.common.Sim;

/** One replica of a key-value store. Most reads are fast; a few hit a slow path. */
public record Replica(int id, double baseMillis, double slowChance, double slowFactor) {
    public String get(String key) throws InterruptedException {
        Sim.io(Sim.latency(baseMillis, slowChance, slowFactor));
        return key + "@v1";
    }
}
