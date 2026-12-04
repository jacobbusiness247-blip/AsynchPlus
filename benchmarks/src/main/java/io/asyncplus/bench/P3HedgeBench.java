package io.asyncplus.bench;

import io.asyncplus.projects.p3hedge.*;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

/** Project 3: three replicas, ~5 ms reads, 10% of reads 10x slower; hedge after 8 ms. */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.SampleTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 2)
@Fork(1)
public class P3HedgeBench {
    @Param({"sequential", "plainJava", "asyncPlus"})
    public String impl;

    private ReplicatedClient client;
    public static final List<Replica> REPLICAS = List.of(
            new Replica(0, 5, 0.1, 10), new Replica(1, 5, 0.1, 10), new Replica(2, 5, 0.1, 10));

    @Setup
    public void setup() {
        client = switch (impl) {
            case "sequential" -> new SequentialClient();
            case "plainJava" -> new PlainJavaClient();
            case "asyncPlus" -> new AsyncPlusClient();
            default -> throw new IllegalArgumentException(impl);
        };
    }

    @Benchmark
    public String get() throws Exception {
        return client.get(REPLICAS, "key", 8);
    }
}
