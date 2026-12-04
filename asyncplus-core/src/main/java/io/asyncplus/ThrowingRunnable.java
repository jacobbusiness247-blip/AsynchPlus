package io.asyncplus;

/** A side-effecting leaf that may throw checked exceptions. */
@FunctionalInterface
public interface ThrowingRunnable {
    void run() throws Exception;
}
