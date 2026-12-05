package io.asyncplus.game;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RecursiveAction;

/**
 * An expert job system in the style of Unity's C# Job System: a work-stealing pool, each system
 * scheduled as a parallel-for job over the agents with a fixed batch size (Unity's
 * {@code innerloopBatchCount}), and the systems chained by job handles (each job depends on the
 * previous one), completed once per frame.
 */
public final class ExpertEngine implements Engine {
    /** Agents per batch; 64 is the usual recommendation for light per-entity jobs. */
    static final int BATCH = Integer.getInteger("gamebench.batch", 64);
    private final ForkJoinPool pool;
    private final boolean fused;

    public ExpertEngine(int workers) {
        this(workers, false);
    }

    /**
     * {@code fused}: the hand-written equivalent of the AsyncPlus fused frame, one parallel-for
     * job that runs all four systems per agent, with no job-handle chain between them.
     */
    public ExpertEngine(int workers, boolean fused) {
        this.pool = new ForkJoinPool(workers);
        this.fused = fused;
    }

    @Override
    public String name() {
        return fused ? "expert-fused" : "expert-jobsystem";
    }

    @Override
    public boolean retargetsInline() {
        return fused;
    }

    /** A job handle: completes when the job and everything it depends on has finished. */
    private CompletableFuture<Void> schedule(World w, Job body, CompletableFuture<Void> dependsOn) {
        Runnable job = () -> pool.invoke(new ParallelFor(w, body, 0, w.n));
        return dependsOn == null ? CompletableFuture.runAsync(job, pool) : dependsOn.thenRunAsync(job, pool);
    }

    @Override
    public void runSystems(World w) {
        if (fused) {
            Job body = w.prioritized ? (ww, k) -> Systems.updateAgent(ww, ww.order[k]) : Systems::updateAgent;
            pool.invoke(new ParallelFor(w, body, 0, w.n));
            return;
        }
        CompletableFuture<Void> ai = schedule(w, Systems::think, null);
        CompletableFuture<Void> path = schedule(w, Systems::plan, ai);
        CompletableFuture<Void> physics = schedule(w, Systems::move, path);
        CompletableFuture<Void> anim = schedule(w, Systems::animate, physics);
        anim.join(); // JobHandle.Complete()
    }

    /** The same parallel-for job with a batch of one chunk. */
    @Override
    public void parallelChunks(int count, java.util.function.IntConsumer body) {
        pool.invoke(new Chunks(body, 0, count));
    }

    private static final class Chunks extends RecursiveAction {
        private final java.util.function.IntConsumer body;
        private final int lo, hi;

        Chunks(java.util.function.IntConsumer body, int lo, int hi) {
            this.body = body;
            this.lo = lo;
            this.hi = hi;
        }

        @Override
        protected void compute() {
            if (hi - lo == 1) {
                body.accept(lo);
                return;
            }
            int mid = (lo + hi) >>> 1;
            invokeAll(new Chunks(body, lo, mid), new Chunks(body, mid, hi));
        }
    }

    /** IJobParallelFor.Execute(index). */
    @FunctionalInterface
    interface Job {
        void execute(World w, int index);
    }

    private static final class ParallelFor extends RecursiveAction {
        private final World w;
        private final Job body;
        private final int lo, hi;

        ParallelFor(World w, Job body, int lo, int hi) {
            this.w = w;
            this.body = body;
            this.lo = lo;
            this.hi = hi;
        }

        @Override
        protected void compute() {
            if (hi - lo <= BATCH) {
                for (int i = lo; i < hi; i++) {
                    body.execute(w, i);
                }
                return;
            }
            int mid = lo + (((hi - lo) / BATCH) / 2) * BATCH;
            if (mid == lo) {
                mid = lo + BATCH;
            }
            invokeAll(new ParallelFor(w, body, lo, mid), new ParallelFor(w, body, mid, hi));
        }
    }

    @Override
    public void close() {
        pool.shutdownNow();
    }
}
