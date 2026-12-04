package io.asyncplus.projects.p1foo;

/** Plain Java without concurrency: cannot stop at the timeout, only detect it afterwards. */
public final class SequentialFoo implements Foo {
    @Override
    public int foo(Services s, long timeoutMillis) throws Exception {
        long start = System.nanoTime();
        int a = s.doWorkA();
        int b = s.doWorkB();
        long elapsed = (System.nanoTime() - start) / 1_000_000;
        return elapsed > timeoutMillis ? 0 : a + b;
    }
}
