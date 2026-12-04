package io.asyncplus.projects.p1foo;

import io.asyncplus.projects.common.Sim;

/** Components A and B from Chapter 3 of the dissertation. */
public record Services(double latencyA, double latencyB) {
    public int doWorkA() throws InterruptedException {
        Sim.io(latencyA);
        return 2;
    }

    public int doWorkB() throws InterruptedException {
        Sim.io(latencyB);
        return 3;
    }
}
