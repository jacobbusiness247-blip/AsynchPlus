package io.asyncplus.game;

import io.asyncplus.Par;

/**
 * AsyncPlus: the plain loops of {@link Systems}, marked {@code @Parallel}, compiled into
 * {@code SystemsPar}. Every iteration is a parallel opportunity; idle cores take the oldest
 * (largest) remaining range, so a range full of crowded agents keeps splitting until it is shared.
 */
public final class AsyncPlusEngine implements Engine {
    private final boolean fused;

    public AsyncPlusEngine(int workers) {
        this(workers, false);
    }

    /** {@code fused}: the frame as one {@code @Parallel} loop over agents ({@link Systems#fusedPass}). */
    public AsyncPlusEngine(int workers, boolean fused) {
        Par.setParallelism(workers);
        this.fused = fused;
    }

    @Override
    public String name() {
        return fused ? "asyncplus-fused" : "asyncplus";
    }

    @Override
    public boolean retargetsInline() {
        return fused;
    }

    @Override
    public void runSystems(World w) {
        if (fused) {
            java.util.function.Supplier<Void> frame = () -> {
                if (w.prioritized) {
                    SystemsPar.fusedPassByPriority(w);
                } else {
                    SystemsPar.fusedPass(w);
                }
                return null;
            };
            if (w.budgeted && w.parDeadline) {
                Par.withDeadline(w.aiDeadline, frame);
            } else {
                Par.run(frame);
            }
            return;
        }
        Par.run(() -> {
            SystemsPar.aiPass(w);
            SystemsPar.pathPass(w);
            SystemsPar.physicsPass(w);
            SystemsPar.animationPass(w);
            return null;
        });
    }

    /** The chunks as a plain {@code Par.sumLong} loop (faster here than recursive {@code Par.bothLong}). */
    @Override
    public void parallelChunks(int count, java.util.function.IntConsumer body) {
        Par.run(() -> Par.sumLong(0, count, t -> {
            body.accept(t);
            return 0L;
        }));
    }

    @Override
    public void close() {
        Par.scheduler().shutdown();
    }
}
