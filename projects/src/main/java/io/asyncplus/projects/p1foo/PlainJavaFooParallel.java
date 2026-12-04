package io.asyncplus.projects.p1foo;

import io.asyncplus.projects.common.Executors2;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Plain Java concurrent version after the requirement change: doWorkA and doWorkB in parallel. */
public final class PlainJavaFooParallel implements Foo {
    private final ExecutorService executor = Executors2.IO;

    @Override
    public int foo(Services s, long timeoutMillis) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        Future<Integer> a = executor.submit(s::doWorkA);
        Future<Integer> b = executor.submit(s::doWorkB);
        try {
            int resA = a.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            int resB = b.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            return resA + resB;
        } catch (TimeoutException e) {
            a.cancel(true);
            b.cancel(true);
            return 0;
        }
    }
}
