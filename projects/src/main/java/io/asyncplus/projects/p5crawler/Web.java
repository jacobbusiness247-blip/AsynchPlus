package io.asyncplus.projects.p5crawler;

import io.asyncplus.projects.common.Sim;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;

/** A simulated web site: {@code pages} pages, each linking to {@code linksPerPage} others. */
public record Web(int pages, int linksPerPage, double fetchMillis, double slowChance, double slowFactor) {

    public static Web defaults() {
        return new Web(2_000, 6, 5.0, 0.05, 8.0);
    }

    /** Fetches a page and returns the ids it links to. */
    public List<Integer> fetch(int page) throws InterruptedException {
        Sim.io(Sim.latency(fetchMillis, slowChance, slowFactor));
        return links(page);
    }

    public List<Integer> links(int page) {
        SplittableRandom r = new SplittableRandom(page * 7919L + 17);
        List<Integer> out = new ArrayList<>(linksPerPage);
        for (int i = 0; i < linksPerPage; i++) {
            out.add(r.nextInt(pages));
        }
        return out;
    }
}
