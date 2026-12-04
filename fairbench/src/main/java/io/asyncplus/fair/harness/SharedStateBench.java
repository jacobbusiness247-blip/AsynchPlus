package io.asyncplus.fair.harness;

import io.asyncplus.fair.bank.*;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

/**
 * Shared-state follow-up on the bank problem: where AsyncPlus's cost comes from and what
 * the Atomic Expression and Parallel For operators recover. Same workload and JMH settings
 * as CpuBench.bank.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 3)
@Fork(value = 1, jvmArgsAppend = {"--enable-preview", "-Xmx6g"})
public class SharedStateBench {
    @Param({"MODERN", "ASYNCPLUS_LIMITER", "ASYNCPLUS_ATOMIC", "ASYNCPLUS_PARFOR"})
    public String variant;

    Bank bank;
    final Bank.Workload work = Bank.Workload.standard();

    @Setup
    public void setup() {
        bank = switch (variant) {
            case "MODERN" -> new ModernBank();
            case "ASYNCPLUS_LIMITER" -> new AsyncPlusBank(16);
            case "ASYNCPLUS_ATOMIC" -> new AsyncPlusAtomicBank(16);
            case "ASYNCPLUS_PARFOR" -> new AsyncPlusParForBank(0);
            default -> throw new IllegalArgumentException(variant);
        };
    }

    @Benchmark
    public Object bank() throws Exception {
        return bank.run(work);
    }
}
