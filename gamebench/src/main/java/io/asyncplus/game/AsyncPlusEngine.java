package io.asyncplus.game;

import io.asyncplus.Par;

/**
 * AsyncPlus: the plain loops of {@link Systems}, marked {@code @Parallel}, compiled into
 * {@code SystemsPar}. Every iteration is a parallel opportunity; idle cores take the oldest
 * (largest) remaining range, so a range full of crowded agents keeps splitting until it is shared.
 */
public final class AsyncPlusEngine implements Engine {
    public AsyncPlusEngine(int workers) {
        Par.setParallelism(workers);
    }

    @Override
    public String name() {
        return "asyncplus";
    }

    @Override
    public void runSystems(World w) {
        Par.run(() -> {
            SystemsPar.aiPass(w);
            SystemsPar.pathPass(w);
            SystemsPar.physicsPass(w);
            SystemsPar.animationPass(w);
            return null;
        });
    }

    @Override
    public void close() {
        Par.scheduler().shutdown();
    }
}
