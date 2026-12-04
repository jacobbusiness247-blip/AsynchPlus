package io.asyncplus.fair.harness;

import io.asyncplus.fair.bank.*;
import io.asyncplus.fair.binarytrees.*;
import io.asyncplus.fair.uts.*;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

/**
 * CPU-bound problems (1, 5, 7). Run once per core count with
 * {@code -XX:ActiveProcessorCount=N} and taskset (see scripts/run_fair.sh). Tuning values
 * come from Tune's sweep (results/fair/tuning.csv).
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 2)
@Measurement(iterations = 5, time = 3)
@Fork(value = 2, jvmArgsAppend = {"--enable-preview", "-Xmx6g"})
public class CpuBench {
    @Param({"SEQUENTIAL", "CLASSIC", "MODERN", "REFERENCE", "ASYNCPLUS"})
    public String style;

    /** Tuned values per style, from the equal-budget sweep in results/fair/tuning.csv. */
    static final int BT_CHUNKS_CLASSIC = 16;
    static final int BT_CHUNKS_MODERN = 16;
    static final int BT_CHUNKS_ASYNCPLUS = 64;
    static final int UTS_BUDGET_CLASSIC = 1_000;
    static final int UTS_BUDGET_MODERN = 1_000;
    static final int UTS_BUDGET_ASYNCPLUS = 1_000;
    static final int BANK_TELLERS_CLASSIC = 64;
    static final int BANK_SHARDS_REFERENCE = 64;
    static final int BANK_INFLIGHT_ASYNCPLUS = 16;

    BinaryTrees bt;
    Uts uts;
    Bank bank;
    final Uts.Params utsParams = Uts.Params.standard();
    final Bank.Workload bankWork = Bank.Workload.standard();

    @Setup
    public void setup() {
        switch (style) {
            case "SEQUENTIAL" -> {
                bt = new SequentialBinaryTrees();
                uts = new SequentialUts();
                bank = new SequentialBank();
            }
            case "CLASSIC" -> {
                bt = new ClassicBinaryTrees(BT_CHUNKS_CLASSIC);
                uts = new ClassicUts(UTS_BUDGET_CLASSIC, 2);
                bank = new ClassicBank(BANK_TELLERS_CLASSIC);
            }
            case "MODERN" -> {
                bt = new ModernBinaryTrees(BT_CHUNKS_MODERN);
                uts = new ModernUts(UTS_BUDGET_MODERN, 2);
                bank = new ModernBank();
            }
            case "REFERENCE" -> {
                bt = new ReferenceBinaryTrees();
                uts = new ReferenceUts();
                bank = new ReferenceBank(BANK_SHARDS_REFERENCE);
            }
            case "ASYNCPLUS" -> {
                bt = new AsyncPlusBinaryTrees(BT_CHUNKS_ASYNCPLUS);
                uts = new AsyncPlusUts(UTS_BUDGET_ASYNCPLUS, 2);
                bank = new AsyncPlusBank(BANK_INFLIGHT_ASYNCPLUS);
            }
            default -> throw new IllegalArgumentException(style);
        }
    }

    @Benchmark
    public Object binaryTrees() throws Exception {
        return bt.run(21);
    }

    @Benchmark
    public long uts() throws Exception {
        return uts.count(utsParams);
    }

    @Benchmark
    public Object bank() throws Exception {
        return bank.run(bankWork);
    }
}
