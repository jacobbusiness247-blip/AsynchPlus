package io.asyncplus.bench;

import io.asyncplus.projects.p1foo.*;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

/** Project 1: the dissertation's Foo. A and B take ~10 ms each; the timeout is 100 ms. */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.SampleTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class P1FooBench {
    @Param({"sequential", "threadsAndLocks", "plainJava", "plainJavaParallel", "asyncPlus", "asyncPlusParallel"})
    public String impl;

    private Foo foo;
    private final Services services = new Services(10, 10);

    @Setup
    public void setup() {
        foo = switch (impl) {
            case "sequential" -> new SequentialFoo();
            case "threadsAndLocks" -> new ThreadsAndLocksFoo();
            case "plainJava" -> new PlainJavaFoo();
            case "plainJavaParallel" -> new PlainJavaFooParallel();
            case "asyncPlus" -> new AsyncPlusFoo();
            case "asyncPlusParallel" -> new AsyncPlusFooParallel();
            default -> throw new IllegalArgumentException(impl);
        };
    }

    @Benchmark
    public int foo() throws Exception {
        return foo.foo(services, 100);
    }
}
