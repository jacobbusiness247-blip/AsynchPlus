package io.asyncplus.projects.p1foo;

import static io.asyncplus.Async.*;

import io.asyncplus.Expr;
import java.time.Duration;

/** AsyncPlus version, requirement 2 as written: doWorkA, then doWorkB. */
public final class AsyncPlusFoo implements Foo {
    @Override
    public int foo(Services s, long timeoutMillis) {
        Expr<Integer> logic = seq(call(s::doWorkA), call(s::doWorkB)).map(p -> p.first() + p.second());
        return logic.race(timer(Duration.ofMillis(timeoutMillis), 0)).run();
    }
}
