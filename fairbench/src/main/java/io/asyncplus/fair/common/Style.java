package io.asyncplus.fair.common;

/**
 * The five implementation styles of the fair benchmark plan. Every problem implements
 * the same interface in each style, against the same tests and inputs.
 */
public enum Style {
    /** Single thread, best algorithm: the floor. */
    SEQUENTIAL,
    /** ExecutorService, Future, locks, latches: what most production code looks like. */
    CLASSIC,
    /** The strongest standard tool for this problem (fork/join, parallel streams, CompletableFuture, StructuredTaskScope). */
    MODERN,
    /** The approach of the problem's published reference implementation, where one exists. */
    REFERENCE,
    /** The library under test. */
    ASYNCPLUS
}
