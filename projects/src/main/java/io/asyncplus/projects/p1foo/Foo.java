package io.asyncplus.projects.p1foo;

/**
 * Chapter 3 specification: return doWorkA() + doWorkB(), or 0 if that takes longer
 * than the timeout.
 */
public interface Foo {
    int foo(Services s, long timeoutMillis) throws Exception;
}
