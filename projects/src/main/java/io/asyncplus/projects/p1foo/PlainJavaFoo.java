package io.asyncplus.projects.p1foo;

import io.asyncplus.projects.common.Executors2;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Plain Java concurrent version, requirement 2 as written: doWorkA, then doWorkB. */
public final class PlainJavaFoo implements Foo {
    private final ExecutorService executor = Executors2.IO;

    @Override
    public int foo(Services s, long timeoutMillis) throws Exception {
        Future<Integer> logic = executor.submit(() -> {
            int a = s.doWorkA();
            int b = s.doWorkB();
            return a + b;
        });
        try {
            return logic.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            logic.cancel(true);
            return 0;
        }
    }
}
