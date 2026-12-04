package io.asyncplus.bench;

import io.asyncplus.projects.p2aggregator.*;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

/** Project 2: product page from six services with a heavy latency tail; optional parts get 40 ms. */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.SampleTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class P2AggregatorBench {
    @Param({"sequential", "plainJava", "asyncPlus"})
    public String impl;

    private PageBuilder builder;
    private final Services services = Services.defaults();

    @Setup
    public void setup() {
        builder = switch (impl) {
            case "sequential" -> new SequentialPageBuilder();
            case "plainJava" -> new PlainJavaPageBuilder();
            case "asyncPlus" -> new AsyncPlusPageBuilder();
            default -> throw new IllegalArgumentException(impl);
        };
    }

    @Benchmark
    public ProductPage page() throws Exception {
        return builder.build(services, 3, 42, 40);
    }
}
