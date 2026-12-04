package io.asyncplus.fair;

import io.asyncplus.fair.agents.*;
import io.asyncplus.fair.bank.*;
import io.asyncplus.fair.binarytrees.*;
import io.asyncplus.fair.fanout.*;
import io.asyncplus.fair.rag.*;
import io.asyncplus.fair.uts.*;
import java.util.List;

/** Every implementation of every problem, with the tuning used in the benchmarks. */
public final class Styles {
    private Styles() {
    }

    public static List<BinaryTrees> binaryTrees() {
        return List.of(new SequentialBinaryTrees(), new ClassicBinaryTrees(16), new ModernBinaryTrees(16),
                new ReferenceBinaryTrees(), new AsyncPlusBinaryTrees(64));
    }

    public static List<Uts> uts() {
        return List.of(new SequentialUts(), new ClassicUts(1_000, 2), new ModernUts(1_000, 2), new ReferenceUts(),
                new AsyncPlusUts(1_000, 2));
    }

    public static List<Bank> banks() {
        return List.of(new SequentialBank(), new ClassicBank(64), new ModernBank(), new ReferenceBank(64),
                new AsyncPlusBank(16));
    }

    public static List<Gateway> gateways() {
        return List.of(new SequentialGateway(), new ClassicGateway(), new ModernGateway(), new StructuredGateway(),
                new AsyncPlusGateway());
    }

    public static List<Agent> agents() {
        return List.of(new SequentialAgent(), new ClassicAgent(), new ModernAgent(), new StructuredAgent(),
                new AsyncPlusAgent());
    }

    public static List<Rag> rags() {
        return List.of(new SequentialRag(), new ClassicRag(), new ModernRag(), new AsyncPlusRag());
    }

    public static String name(Object o) {
        return o.getClass().getSimpleName();
    }
}
