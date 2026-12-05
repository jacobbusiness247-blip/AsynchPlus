package io.asyncplus.game;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * The typical engine job system: a fixed pool with one worker per core, and the map split into
 * one region (a vertical strip) per worker. Each system runs one job per region and waits for
 * all of them. A crowded region keeps its worker busy while the others wait at the barrier.
 */
public final class TypicalEngine implements Engine {
    private final int workers;
    private final ExecutorService pool;
    private int[][] regions;
    private int[] regionSize;

    public TypicalEngine(int workers) {
        this.workers = workers;
        this.pool = Executors.newFixedThreadPool(workers);
    }

    @Override
    public String name() {
        return "typical-fixed-regions";
    }

    @Override
    public void runSystems(World w) {
        assignRegions(w);
        runSystem(w, 0);
        runSystem(w, 1);
        runSystem(w, 2);
        runSystem(w, 3);
    }

    private void assignRegions(World w) {
        if (regions == null) {
            regions = new int[workers][w.n];
            regionSize = new int[workers];
        }
        java.util.Arrays.fill(regionSize, 0);
        float strip = w.size / workers;
        for (int i = 0; i < w.n; i++) {
            int r = Math.min(workers - 1, (int) (w.px[i] / strip));
            regions[r][regionSize[r]++] = i;
        }
    }

    private void runSystem(World w, int system) {
        List<Future<?>> jobs = new ArrayList<>(workers);
        for (int r = 0; r < workers; r++) {
            int[] agents = regions[r];
            int count = regionSize[r];
            jobs.add(pool.submit(() -> {
                for (int k = 0; k < count; k++) {
                    int i = agents[k];
                    switch (system) {
                        case 0 -> Systems.think(w, i);
                        case 1 -> Systems.plan(w, i);
                        case 2 -> Systems.move(w, i);
                        default -> Systems.animate(w, i);
                    }
                }
            }));
        }
        for (Future<?> f : jobs) {
            try {
                f.get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            } catch (ExecutionException e) {
                throw new IllegalStateException(e.getCause());
            }
        }
    }

    @Override
    public void close() {
        pool.shutdownNow();
    }
}
