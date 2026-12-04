package io.asyncplus.projects.p1foo;

import static io.asyncplus.Async.*;

import io.asyncplus.Expr;
import java.time.Duration;

/** AsyncPlus version after the requirement change: doWorkA |+| doWorkB. */
public final class AsyncPlusFooParallel implements Foo {
    @Override
    public int foo(Services s, long timeoutMillis) {
        Expr<Integer> logic = call(s::doWorkA).plus(call(s::doWorkB));
        return logic.race(timer(Duration.ofMillis(timeoutMillis), 0)).run();
    }
}
