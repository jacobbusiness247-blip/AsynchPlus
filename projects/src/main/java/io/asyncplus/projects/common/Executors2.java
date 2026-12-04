package io.asyncplus.projects.common;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Shared executor for the plain-Java concurrent versions. It uses virtual threads,
 * the same carrier AsyncPlus uses, so the comparison measures the programming model
 * and not the thread type.
 */
public final class Executors2 {
    public static final ExecutorService IO = Executors.newVirtualThreadPerTaskExecutor();

    private Executors2() {
    }
}
